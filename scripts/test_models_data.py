"""Tests of models_data.py. Every test works in memory or in a temporary directory, never on the network."""

from __future__ import annotations

import contextlib
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import models_data  # noqa: E402

TESTDATA = Path(__file__).resolve().parent / "testdata"
REGISTRY = (TESTDATA / "models_dev_subset.json").read_bytes()
TODAY = "2026-12-03"

DEFAULT_TOML = """\
[core]
home = "~/.cox"

[providers.anthropic]
base_url = "https://api.anthropic.com"
models = [{id="claude-haiku-4-5", display_name="Claude Haiku 4.5", context_window=200000, efforts=["low"], images=true}]

[providers.local]
model = "qwen3-coder"
models = [{id="qwen3-coder", context_window=32768, efforts=["low", "high", "xhigh"]}]

[providers.lmstudio]
model = ""

[providers.gemini]
models = [{id="gemini-3.8-flash", context_window=1048576, efforts=["low"], reasoning_effort=true, images=true}]
"""

PRICES_TOML = """\
# a header the JSON does not keep
[[model]]
id = "claude-haiku-4-5"
input = 1.0
output = 5.0
cache_write = 1.25
cache_read = 0.10
verified_on = "2026-09-02"
source_url = "https://platform.claude.com/docs/pricing"

[[model]]
id = "qwen3-coder"
input = 0.0
output = 0.0
cache_write = 0.0
cache_read = 0.0
verified_on = "2026-09-04"
source_url = "local inference, no billing"

[[model]]
id = "gemini-3.8-flash"
input = 0.75
output = 3.75
cache_write = 0.0
cache_read = 0.075
verified_on = "2026-09-29"
source_url = "https://models.dev"
"""


def model(section: str, model_id: str, **fields: object) -> dict[str, object]:
    return {"section": section, "id": model_id, "context_window": 1000} | fields


def price(model_id: str, rates: tuple[float, float, float, float] = (1.0, 2.0, 0.0, 0.1), **fields: object) -> dict:
    row = dict(zip(models_data.RATE_KEYS, rates))
    return {"id": model_id} | row | {"verified_on": "2026-09-04", "source_url": "https://models.dev"} | fields


class ArchiveTest(unittest.TestCase):
    def test_keeps_the_section_the_order_and_every_declared_field(self) -> None:
        rows = models_data.models_from_default(DEFAULT_TOML)

        self.assertEqual(["claude-haiku-4-5", "qwen3-coder", "gemini-3.8-flash"], [row["id"] for row in rows])
        self.assertEqual(["anthropic", "local", "gemini"], [row["section"] for row in rows])
        self.assertEqual("Claude Haiku 4.5", rows[0]["display_name"])
        self.assertNotIn("display_name", rows[1])
        self.assertIs(True, rows[2]["reasoning_effort"])
        self.assertEqual(list(models_data.MODEL_KEYS[:2]), list(rows[0])[:2])

    def test_a_field_the_script_does_not_know_stops_the_import(self) -> None:
        text = '[providers.x]\nmodels = [{id="m", context_window=1, max_output=5}]\n'

        with self.assertRaises(ValueError) as raised:
            models_data.models_from_default(text)

        self.assertIn("max_output", str(raised.exception))

    def test_price_rows_keep_their_date_and_source(self) -> None:
        rows = models_data.prices_from_toml(PRICES_TOML)

        self.assertEqual(3, len(rows))
        self.assertEqual(list(models_data.PRICE_KEYS), list(rows[0]))
        self.assertEqual("2026-09-02", rows[0]["verified_on"])
        self.assertEqual("local inference, no billing", rows[1]["source_url"])
        self.assertEqual(0.1, rows[0]["cache_read"])

    def test_a_price_row_missing_a_field_is_rejected(self) -> None:
        with self.assertRaises(ValueError):
            models_data.prices_from_toml('[[model]]\nid = "m"\ninput = 1.0\n')

    def test_imports_an_archive_checkout_into_valid_data(self) -> None:
        archive = Path(self.enterContext(tempfile.TemporaryDirectory()))
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        for path, text in ((models_data.ARCHIVE_DEFAULT, DEFAULT_TOML), (models_data.ARCHIVE_PRICES, PRICES_TOML)):
            (archive / path).parent.mkdir(parents=True, exist_ok=True)
            (archive / path).write_text(text, encoding="utf-8")

        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, models_data.main(["--archive", str(archive)], root=root))

        self.assertEqual([], models_data.check(root / models_data.DATA))


class RenderTest(unittest.TestCase):
    def test_writes_keys_in_their_fixed_order_and_ends_with_one_newline(self) -> None:
        texts = models_data.rendered([{"images": True, "id": "m", "context_window": 1, "section": "s"}], [])

        self.assertTrue(texts[models_data.MODELS_FILE].endswith("}\n"))
        row = json.loads(texts[models_data.MODELS_FILE])["models"][0]
        self.assertEqual(["section", "id", "context_window", "images"], list(row))

    def test_keeps_text_outside_ascii(self) -> None:
        texts = models_data.rendered([model("s", "m", display_name="Модель")], [])

        self.assertIn("Модель", texts[models_data.MODELS_FILE])


class ProblemsTest(unittest.TestCase):
    def test_consistent_rows_have_no_problems(self) -> None:
        self.assertEqual([], models_data.problems([model("a", "m", efforts=["low", "xhigh"])], [price("m")]))

    def test_an_unknown_effort_is_a_problem(self) -> None:
        found = models_data.problems([model("a", "m", efforts=["max"])], [price("m")])

        self.assertEqual(["model `m`: unknown effort 'max'"], found)

    def test_an_effort_listed_twice_is_a_problem(self) -> None:
        found = models_data.problems([model("a", "m", efforts=["low", "low"])], [price("m")])

        self.assertEqual(["model `m`: an effort is listed twice"], found)

    def test_a_model_listed_twice_is_a_problem(self) -> None:
        found = models_data.problems([model("a", "m"), model("b", "m")], [price("m")])

        self.assertEqual(["model `m` is listed twice"], found)

    def test_a_price_listed_twice_is_a_problem(self) -> None:
        found = models_data.problems([model("a", "m")], [price("m"), price("m")])

        self.assertEqual(["price `m` is listed twice"], found)

    def test_a_model_without_a_price_is_a_problem(self) -> None:
        found = models_data.problems([model("a", "m"), model("b", "n")], [price("m")])

        self.assertEqual(["model `n` in [providers.b] has no price row"], found)

    def test_a_price_without_a_model_is_allowed(self) -> None:
        self.assertEqual([], models_data.problems([], [price("only-priced")]))

    def test_malformed_fields_are_problems(self) -> None:
        rows = [
            {"section": "a", "id": "m", "context_window": True, "images": "yes", "extra": 1},
            {"id": "n", "context_window": -1},
        ]

        found = models_data.problems(rows, [price("m", rates=(1.0, -2.0, 0.0, 0.0), verified_on="soon")])

        self.assertIn("model `m`: context_window is not a whole number of tokens", found)
        self.assertIn("model `m`: images is not true or false", found)
        self.assertIn("model `m`: unknown field extra", found)
        self.assertIn("model `n`: missing section", found)
        self.assertIn("model `n`: context_window is not a whole number of tokens", found)
        self.assertIn("price `m`: output is not a rate of zero or more", found)
        self.assertIn("price `m`: verified_on is not an ISO date", found)

    def test_a_price_with_an_extra_field_is_a_problem(self) -> None:
        found = models_data.problems([], [price("m", currency="EUR")])

        self.assertEqual(1, len(found))
        self.assertIn("currency", found[0])


class CheckTest(unittest.TestCase):
    def setUp(self) -> None:
        self.directory = Path(self.enterContext(tempfile.TemporaryDirectory()))

    def test_written_data_has_no_problems_and_rewriting_it_changes_nothing(self) -> None:
        rows = ([model("a", "m")], [price("m")])

        self.assertEqual(["models.json", "prices.json"], models_data.write(self.directory, *rows))
        self.assertEqual([], models_data.check(self.directory))
        self.assertEqual([], models_data.write(self.directory, *rows))

    def test_inconsistent_rows_are_not_written(self) -> None:
        with self.assertRaises(ValueError):
            models_data.write(self.directory, [model("a", "m")], [])

        self.assertEqual([], list(self.directory.iterdir()))

    def test_a_missing_file_is_reported(self) -> None:
        self.assertEqual(["models.json: missing"], models_data.check(self.directory))

    def test_a_file_that_is_not_json_is_reported(self) -> None:
        models_data.write(self.directory, [model("a", "m")], [price("m")])
        (self.directory / "prices.json").write_text("{", encoding="utf-8")

        self.assertIn("prices.json: not JSON", models_data.check(self.directory)[0])

    def test_a_file_of_the_wrong_shape_is_reported(self) -> None:
        models_data.write(self.directory, [model("a", "m")], [price("m")])
        (self.directory / "models.json").write_text('{"rows": []}\n', encoding="utf-8")

        self.assertIn('single key "models"', models_data.check(self.directory)[0])

    def test_a_hand_reformatted_file_is_reported(self) -> None:
        models_data.write(self.directory, [model("a", "m")], [price("m")])
        path = self.directory / "prices.json"
        path.write_text(json.dumps(json.loads(path.read_text(encoding="utf-8"))), encoding="utf-8")

        self.assertEqual(["prices.json: not in canonical form (edited by hand?)"], models_data.check(self.directory))

    def test_a_file_too_large_to_embed_is_refused(self) -> None:
        rows = [model("a", f"model-{index:04}", display_name="x" * 200) for index in range(150)]

        with self.assertRaises(ValueError) as raised:
            models_data.write(self.directory, rows, [price(row["id"]) for row in rows])

        self.assertIn("models.json", str(raised.exception))

    def test_check_mode_exits_1_and_names_the_problem(self) -> None:
        stderr = io.StringIO()

        with contextlib.redirect_stderr(stderr):
            self.assertEqual(1, models_data.main(["--check"], root=self.directory))

        self.assertIn("models.json: missing", stderr.getvalue())

    def test_the_committed_data_passes_the_check(self) -> None:
        self.assertEqual([], models_data.check(models_data.ROOT / models_data.DATA))


class EffortForTest(unittest.TestCase):
    def test_effort_values_map_low_medium_high_xhigh_and_max(self) -> None:
        options = [{"type": "effort", "values": ["low", "medium", "high", "xhigh", "max"]}]

        self.assertEqual(["low", "medium", "high", "xhigh"], models_data.cox_effort_for(options))

    def test_medium_maps_to_medium_not_high(self) -> None:
        self.assertEqual(["medium"], models_data.cox_effort_for([{"type": "effort", "values": ["medium"]}]))

    def test_effort_without_low_or_xhigh_omits_them(self) -> None:
        self.assertEqual(["high", "xhigh"], models_data.cox_effort_for([{"type": "effort", "values": ["high", "max"]}]))

    def test_none_and_minimal_are_not_cox_efforts(self) -> None:
        options = [{"type": "effort", "values": ["none", "minimal", "low"]}]

        self.assertEqual(["low"], models_data.cox_effort_for(options))

    def test_toggle_only_maps_to_all_four(self) -> None:
        self.assertEqual(list(models_data.EFFORTS), models_data.cox_effort_for([{"type": "toggle"}]))

    def test_toggle_alongside_effort_uses_the_effort_values(self) -> None:
        options = [{"type": "toggle"}, {"type": "effort", "values": ["low"]}]

        self.assertEqual(["low"], models_data.cox_effort_for(options))

    def test_unrecognised_shapes_return_none(self) -> None:
        for shape in (None, [], [{"type": "budget_tokens", "min": 1024}]):
            with self.subTest(shape=shape):
                self.assertIsNone(models_data.cox_effort_for(shape))


class ValidateRegistryTest(unittest.TestCase):
    def test_accepts_the_registry_shape(self) -> None:
        self.assertIn("anthropic", models_data.validate_registry(REGISTRY))

    def test_rejects_non_json(self) -> None:
        with self.assertRaises(ValueError):
            models_data.validate_registry(b"not json")

    def test_rejects_a_registry_with_no_anthropic_provider(self) -> None:
        with self.assertRaises(ValueError):
            models_data.validate_registry(json.dumps({"openai": {}}).encode())


# The archive's vendor fixture as rows: stale windows, efforts and rates that models.dev corrects.
FIXTURE_MODELS = [
    model("anthropic", "claude-haiku-4-5", context_window=111111, efforts=["low"]),
    model("anthropic", "claude-sonnet-5", context_window=1000000, efforts=["low", "high"]),
    model("openai", "gpt-5.1", context_window=999999, efforts=["low"]),
    model("moonshot", "kimi-k2.6", context_window=262144, efforts=["low", "high"]),
    model("moonshot", "kimi-k2.7-code", context_window=262144, efforts=["low", "high", "xhigh"]),
    model("z-ai", "glm-5.2", context_window=1000000, efforts=["low", "high", "xhigh"]),
    model("openrouter", "qwen/qwen3-coder-plus", context_window=1000000, efforts=["low", "high", "xhigh"]),
    model("deepseek", "deepseek-v4-pro", context_window=1000000, efforts=["high", "xhigh"]),
    model("local", "qwen3-coder", context_window=32768, efforts=["low", "high", "xhigh"]),
]
ANTHROPIC_PAGE = {"verified_on": "2026-09-02", "source_url": "https://platform.claude.com/docs/pricing"}
FIXTURE_PRICES = [
    price("claude-haiku-4-5", (1.0, 5.0, 1.25, 0.10), **ANTHROPIC_PAGE),
    price("claude-sonnet-5", (999.0, 10.0, 2.5, 0.20), **ANTHROPIC_PAGE),
    price("gpt-5.1", (1.25, 10.0, 0.0, 0.999)),
    price("kimi-k2.6", (0.95, 4.0, 0.0, 0.16)),
    price("kimi-k2.7-code", (0.95, 4.0, 0.0, 0.19)),
    price("glm-5.2", (1.4, 4.4, 0.0, 0.26)),
    price("qwen/qwen3-coder-plus", (0.65, 3.25, 0.8125, 0.13)),
    price("deepseek-v4-pro", (0.435, 0.87, 0.0, 0.003625)),
    price("qwen3-coder", (0.0, 0.0, 0.0, 0.0), source_url="local inference, no billing"),
]


def by_id(rows: list[dict]) -> dict[str, dict]:
    return {row["id"]: row for row in rows}


class ModelsDevTest(unittest.TestCase):
    def refreshed(self, body: bytes = REGISTRY, today: str = TODAY, **options: object) -> tuple[dict, dict, list]:
        report: list[str] = []
        models, prices = models_data.from_models_dev(
            FIXTURE_MODELS, FIXTURE_PRICES, body, today=today, report=report, **options
        )
        return by_id(models), by_id(prices), report

    def test_takes_context_window_and_efforts(self) -> None:
        models, _, _ = self.refreshed()

        self.assertEqual(["low", "medium", "high", "xhigh"], models["claude-sonnet-5"]["efforts"])
        self.assertEqual(1000000, models["claude-sonnet-5"]["context_window"])
        # budget_tokens is not recognised: the efforts stay, the window still comes from `limit`.
        self.assertEqual(["low"], models["claude-haiku-4-5"]["efforts"])
        self.assertEqual(200000, models["claude-haiku-4-5"]["context_window"])
        self.assertEqual(["low", "medium", "high"], models["gpt-5.1"]["efforts"])
        self.assertEqual(400000, models["gpt-5.1"]["context_window"])
        self.assertEqual(list(models_data.EFFORTS), models["kimi-k2.6"]["efforts"])
        self.assertEqual(["high", "xhigh"], models["glm-5.2"]["efforts"])
        self.assertEqual(["low", "high", "xhigh"], models["qwen/qwen3-coder-plus"]["efforts"])

    def test_rows_models_dev_does_not_have_are_kept_and_reported(self) -> None:
        models, prices, report = self.refreshed()

        for model_id in ("kimi-k2.7-code", "deepseek-v4-pro", "qwen3-coder"):
            self.assertEqual(by_id(FIXTURE_MODELS)[model_id], models[model_id], model_id)
            self.assertEqual(by_id(FIXTURE_PRICES)[model_id], prices[model_id], model_id)
            self.assertIn(f"prices.json: `{model_id}` not found on models.dev, kept", report)
        self.assertIn("models.json: models.dev has no provider `deepseek`, its sections are kept", report)

    def test_takes_the_models_dev_name_as_display_name(self) -> None:
        models, _, _ = self.refreshed()

        self.assertEqual("Claude Sonnet 5", models["claude-sonnet-5"]["display_name"])
        self.assertEqual("Kimi K2.6", models["kimi-k2.6"]["display_name"])
        # No name (glm-5.2), a blank one (qwen/qwen3-coder-plus), no row at all (kimi-k2.7-code): the id is shown.
        for model_id in ("glm-5.2", "qwen/qwen3-coder-plus", "kimi-k2.7-code"):
            self.assertNotIn("display_name", models[model_id], model_id)

    def test_a_renamed_model_gets_the_new_name(self) -> None:
        renamed = json.loads(REGISTRY)
        renamed["anthropic"]["models"]["claude-sonnet-5"]["name"] = "Claude Sonnet 5 (new)"

        models, _, _ = self.refreshed(json.dumps(renamed).encode())

        self.assertEqual("Claude Sonnet 5 (new)", models["claude-sonnet-5"]["display_name"])

    def test_names_only_takes_the_names_and_nothing_else(self) -> None:
        models, prices, _ = self.refreshed(names_only=True)

        self.assertEqual("Claude Sonnet 5", models["claude-sonnet-5"]["display_name"])
        self.assertEqual(["low", "high"], models["claude-sonnet-5"]["efforts"])
        self.assertEqual(111111, models["claude-haiku-4-5"]["context_window"])
        self.assertEqual(by_id(FIXTURE_PRICES), prices)

    def test_a_changed_rate_is_taken_and_restamped(self) -> None:
        _, prices, _ = self.refreshed()

        gpt = prices["gpt-5.1"]
        self.assertEqual((1.25, 0.125), (gpt["input"], gpt["cache_read"]))
        self.assertEqual((TODAY, "https://models.dev"), (gpt["verified_on"], gpt["source_url"]))
        for model_id in ("kimi-k2.6", "glm-5.2", "qwen/qwen3-coder-plus"):
            self.assertEqual(by_id(FIXTURE_PRICES)[model_id], prices[model_id], model_id)

    def test_an_anthropic_discrepancy_is_reported_and_never_overwritten(self) -> None:
        _, prices, report = self.refreshed()

        self.assertEqual(by_id(FIXTURE_PRICES)["claude-sonnet-5"], prices["claude-sonnet-5"])
        self.assertTrue(any("`claude-sonnet-5` differs from models.dev" in line for line in report))
        self.assertFalse(any("`claude-haiku-4-5` differs" in line for line in report))

    def test_a_rerun_on_a_later_day_with_the_same_data_changes_nothing(self) -> None:
        report: list[str] = []
        first = models_data.from_models_dev(FIXTURE_MODELS, FIXTURE_PRICES, REGISTRY, today="2020-01-01", report=report)

        second = models_data.from_models_dev(*first, REGISTRY, today="2099-12-31", report=report)

        self.assertEqual(first, second)
        self.assertEqual("2020-01-01", by_id(second[1])["gpt-5.1"]["verified_on"])

    def test_a_malformed_registry_is_rejected(self) -> None:
        with self.assertRaises(ValueError):
            self.refreshed(b"not json")

    def test_a_google_row_fills_the_gemini_section_and_its_price(self) -> None:
        # The numbers are test values, not Google's prices.
        registry = {
            "anthropic": {"models": {}},
            "google": {
                "models": {
                    "gemini-3.8-flash": {
                        "name": "Gemini 3.8 Flash",
                        "limit": {"context": 1048576},
                        "cost": {"input": 0.5, "output": 3.0, "cache_read": 0.05},
                        "reasoning_options": [{"type": "effort", "values": ["minimal", "low", "medium", "high"]}],
                    }
                }
            },
        }
        rows = [model("gemini", "gemini-3.8-flash", context_window=0, efforts=[], reasoning_effort=True)]
        report: list[str] = []

        models, prices = models_data.from_models_dev(
            rows, [price("gemini-3.8-flash", (0.0, 0.0, 0.0, 0.0))], json.dumps(registry).encode(), today=TODAY, report=report
        )

        self.assertEqual("Gemini 3.8 Flash", models[0]["display_name"])
        self.assertEqual(1048576, models[0]["context_window"])
        self.assertEqual(["low", "medium", "high"], models[0]["efforts"])
        self.assertIs(True, models[0]["reasoning_effort"])
        self.assertEqual((0.5, 3.0, 0.0, 0.05), tuple(prices[0][key] for key in models_data.RATE_KEYS))
        self.assertEqual(TODAY, prices[0]["verified_on"])
        self.assertEqual([], report)

    def test_images_follows_the_input_modalities(self) -> None:
        registry = {
            "deepseek": {
                "models": {
                    "deepseek-v4-pro": {"modalities": {"input": ["text"], "output": ["text"]}},
                    "deepseek-v4-flash": {"modalities": {"input": ["text", "image"], "output": ["text"]}},
                    "deepseek-v4-lite": {"name": "DeepSeek V4 Lite"},
                }
            }
        }
        rows = [
            model("deepseek", "deepseek-v4-pro", efforts=["high"]),
            model("deepseek", "deepseek-v4-flash", efforts=["high"], images=False),
            model("deepseek", "deepseek-v4-lite", efforts=["high"]),
        ]

        refreshed = by_id(models_data.refresh_models(rows, registry, False, []))

        self.assertIs(False, refreshed["deepseek-v4-pro"]["images"])
        self.assertIs(True, refreshed["deepseek-v4-flash"]["images"])
        self.assertNotIn("images", refreshed["deepseek-v4-lite"])

    def test_the_mode_rewrites_the_data_files_and_never_needs_the_network(self) -> None:
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        models_data.write(root / models_data.DATA, FIXTURE_MODELS, FIXTURE_PRICES)
        registry = root / "api.json"
        registry.write_bytes(REGISTRY)

        with contextlib.redirect_stdout(io.StringIO()) as stdout:
            self.assertEqual(0, models_data.main(["--models-dev", str(registry)], root=root, today=TODAY))

        self.assertIn("updated data/models/prices.json", stdout.getvalue())
        _, prices = models_data.read(root / models_data.DATA)
        self.assertEqual(0.125, by_id(prices)["gpt-5.1"]["cache_read"])


if __name__ == "__main__":
    unittest.main()
