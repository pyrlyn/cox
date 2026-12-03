"""Write and check the model catalog and price table cox embeds.

    mise run models:gen -- --archive <archive checkout>   take the rows the archive shipped
    mise run models:gen -- --models-dev <api.json>        refresh the rows from a saved models.dev registry
    mise run models:gen                                   rewrite data/models/ in its canonical form
    mise run models:check                                 fail when data/models/ is malformed or inconsistent

The archive (pyrlyn-archive/cox at 1e4aa23) kept its built-in model rows in the `[providers.*].models` arrays of
`crates/cox-protocol/default.toml` and its prices in `crates/cox-provider/prices.toml`. cox has no TOML parser until
the config work of K5, and the data is embedded into the program as one string literal per file, so it lives here as
JSON: `models.json` (one row per listed model, with the section that lists it) and `prices.json` (one row per priced
model). Nothing in data/models/ is edited by hand; every change goes through this script.

`--models-dev` is the archive's `cox-vendor models` over the JSON rows: it reads a models.dev registry
(https://models.dev/api.json) that someone saved to a file, and never downloads anything itself. It never adds or
drops a row: an id models.dev does not have is reported and kept as it is.
Standard library only.
"""

from __future__ import annotations

import argparse
import json
import sys
import tomllib
from collections import Counter
from datetime import date
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
DATA = Path("data/models")
MODELS_FILE = "models.json"
PRICES_FILE = "prices.json"

ARCHIVE_DEFAULT = Path("crates/cox-protocol/default.toml")
ARCHIVE_PRICES = Path("crates/cox-provider/prices.toml")

# Each file is compiled in as one string literal; the build refuses one above 32 KiB, so stay clear of it.
MAX_FILE_BYTES = 30_000

# cox's effort names, in the order a row lists them.
EFFORTS = ("low", "medium", "high", "xhigh")

# Every field a model row may have, in the order it is written. A field the archive has and this list lacks stops
# the import instead of being dropped.
MODEL_KEYS = ("section", "id", "display_name", "context_window", "efforts", "reasoning_effort", "images")
REQUIRED_MODEL_KEYS = ("section", "id", "context_window")
PRICE_KEYS = ("id", "input", "output", "cache_write", "cache_read", "verified_on", "source_url")
RATE_KEYS = ("input", "output", "cache_write", "cache_read")

# cox section -> models.dev provider id. A section missing here (local, typesafe) has no models.dev counterpart and
# is never touched by --models-dev.
PROVIDER_TO_MODELS_DEV = {
    "anthropic": "anthropic",
    "openai": "openai",
    "deepseek": "deepseek",
    "openrouter": "openrouter",
    "moonshot": "moonshotai",
    "z-ai": "zai",
    "gemini": "google",
}
MODELS_DEV_SOURCE = "https://models.dev"
# Differences below this are float noise, not a price change.
RATE_TOLERANCE = 1e-9

Rows = list[dict[str, Any]]


def ordered(row: dict[str, Any], keys: tuple[str, ...]) -> dict[str, Any]:
    """Returns [row] with its keys in the order of [keys]; a key outside [keys] is kept after them."""
    known = {key: row[key] for key in keys if key in row}
    return known | {key: value for key, value in row.items() if key not in keys}


def models_from_default(toml_text: str) -> list[dict[str, Any]]:
    """Returns the model rows of every `[providers.*].models` array of a default.toml, in file order."""
    rows = []
    for section, table in tomllib.loads(toml_text).get("providers", {}).items():
        for entry in table.get("models", []):
            unknown = sorted(set(entry) - set(MODEL_KEYS))
            if unknown:
                raise ValueError(f"[providers.{section}] `{entry.get('id')}` has fields this script lacks: {unknown}")
            rows.append(ordered({"section": section} | entry, MODEL_KEYS))
    return rows


def prices_from_toml(toml_text: str) -> list[dict[str, Any]]:
    """Returns the `[[model]]` rows of a prices.toml, in file order."""
    rows = []
    for entry in tomllib.loads(toml_text).get("model", []):
        if set(entry) != set(PRICE_KEYS):
            raise ValueError(f"price `{entry.get('id')}`: has fields {sorted(entry)}, expected {sorted(PRICE_KEYS)}")
        rows.append(ordered(entry, PRICE_KEYS))
    return rows


def from_archive(archive: Path) -> tuple[list[dict[str, Any]], list[dict[str, Any]]]:
    """Returns the model and price rows an archive checkout shipped."""
    models = models_from_default((archive / ARCHIVE_DEFAULT).read_text(encoding="utf-8"))
    prices = prices_from_toml((archive / ARCHIVE_PRICES).read_text(encoding="utf-8"))
    return models, prices


def render(key: str, rows: list[dict[str, Any]]) -> str:
    """Returns the canonical text of one data file."""
    return json.dumps({key: rows}, indent=2, ensure_ascii=False) + "\n"


def rendered(models: list[dict[str, Any]], prices: list[dict[str, Any]]) -> dict[str, str]:
    """Returns the canonical text of both data files, keyed by file name."""
    return {
        MODELS_FILE: render("models", [ordered(row, MODEL_KEYS) for row in models]),
        PRICES_FILE: render("prices", [ordered(row, PRICE_KEYS) for row in prices]),
    }


def is_int(value: Any) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def is_text(value: Any) -> bool:
    return isinstance(value, str) and value.strip() != ""


def model_problems(row: Any) -> list[str]:
    """Returns what is wrong with one model row on its own."""
    if not isinstance(row, dict):
        return [f"model row {row!r} is not an object"]
    name = f"model `{row.get('id')}`"
    problems = [f"{name}: missing {key}" for key in REQUIRED_MODEL_KEYS if key not in row]
    problems += [f"{name}: unknown field {key}" for key in row if key not in MODEL_KEYS]
    problems += [
        f"{name}: {key} is not text"
        for key in ("section", "id", "display_name")
        if key in row and not is_text(row[key])
    ]
    if "context_window" in row and not (is_int(row["context_window"]) and row["context_window"] >= 0):
        problems.append(f"{name}: context_window is not a whole number of tokens")
    problems += [
        f"{name}: {key} is not true or false"
        for key in ("reasoning_effort", "images")
        if key in row and not isinstance(row[key], bool)
    ]
    efforts = row.get("efforts", [])
    if not isinstance(efforts, list):
        problems.append(f"{name}: efforts is not a list")
    else:
        problems += [f"{name}: unknown effort {effort!r}" for effort in efforts if effort not in EFFORTS]
        if len(set(map(str, efforts))) != len(efforts):
            problems.append(f"{name}: an effort is listed twice")
    return problems


def price_problems(row: Any) -> list[str]:
    """Returns what is wrong with one price row on its own."""
    if not isinstance(row, dict):
        return [f"price row {row!r} is not an object"]
    name = f"price `{row.get('id')}`"
    if set(row) != set(PRICE_KEYS):
        return [f"{name}: has fields {sorted(row)}, expected {sorted(PRICE_KEYS)}"]
    problems = [f"{name}: {key} is not text" for key in ("id", "source_url") if not is_text(row[key])]
    for key in RATE_KEYS:
        value = row[key]
        if isinstance(value, bool) or not isinstance(value, (int, float)) or value < 0:
            problems.append(f"{name}: {key} is not a rate of zero or more")
    try:
        date.fromisoformat(row["verified_on"])
    except (TypeError, ValueError):
        problems.append(f"{name}: verified_on is not an ISO date")
    return problems


def duplicates(ids: list[str]) -> list[str]:
    return sorted(item for item, count in Counter(ids).items() if count > 1)


def problems(models: Any, prices: Any) -> list[str]:
    """Returns one line per thing that is wrong with the rows, alone or together."""
    if not isinstance(models, list) or not isinstance(prices, list):
        return ["the models and prices must each be a list of rows"]
    found = [problem for row in models for problem in model_problems(row)]
    found += [problem for row in prices for problem in price_problems(row)]
    if found:
        return found
    found += [f"model `{item}` is listed twice" for item in duplicates([row["id"] for row in models])]
    found += [f"price `{item}` is listed twice" for item in duplicates([row["id"] for row in prices])]
    # The archive's ledger had to price every model a user can route to without a price file of their own.
    priced = {row["id"] for row in prices}
    found += [
        f"model `{row['id']}` in [providers.{row['section']}] has no price row"
        for row in models
        if row["id"] not in priced
    ]
    return found


def read(directory: Path) -> tuple[Any, Any]:
    """Returns the rows of both data files. Raises ValueError when a file is missing or is not the expected shape."""
    files = {}
    for name, key in ((MODELS_FILE, "models"), (PRICES_FILE, "prices")):
        path = directory / name
        if not path.is_file():
            raise ValueError(f"{name}: missing")
        try:
            parsed = json.loads(path.read_text(encoding="utf-8"))
        except json.JSONDecodeError as error:
            raise ValueError(f"{name}: not JSON: {error}") from error
        if not isinstance(parsed, dict) or set(parsed) != {key}:
            raise ValueError(f'{name}: expected one object with the single key "{key}"')
        files[key] = parsed[key]
    return files["models"], files["prices"]


def check(directory: Path) -> list[str]:
    """Returns one line per problem with the data files: shape, consistency, size and canonical form."""
    try:
        models, prices = read(directory)
    except ValueError as error:
        return [str(error)]
    found = problems(models, prices)
    if found:
        return found
    for name, text in rendered(models, prices).items():
        actual = (directory / name).read_text(encoding="utf-8")
        if actual != text:
            found.append(f"{name}: not in canonical form (edited by hand?)")
        if len(actual.encode("utf-8")) >= MAX_FILE_BYTES:
            found.append(f"{name}: {len(actual.encode('utf-8'))} bytes, the limit is {MAX_FILE_BYTES}; split it")
    return found


def write(directory: Path, models: list[dict[str, Any]], prices: list[dict[str, Any]]) -> list[str]:
    """Writes the files whose text changed and returns their names. Writes nothing when the rows have a problem."""
    found = problems(models, prices)
    if found:
        raise ValueError("\n".join(found))
    texts = rendered(models, prices)
    oversized = [name for name, text in texts.items() if len(text.encode("utf-8")) >= MAX_FILE_BYTES]
    if oversized:
        raise ValueError(f"over {MAX_FILE_BYTES} bytes: {', '.join(oversized)}; split them")
    directory.mkdir(parents=True, exist_ok=True)
    changed = []
    for name, text in texts.items():
        target = directory / name
        if not target.is_file() or target.read_text(encoding="utf-8") != text:
            target.write_text(text, encoding="utf-8")
            changed.append(name)
    return changed


def validate_registry(body: bytes) -> dict[str, Any]:
    """Returns a models.dev registry. Raises ValueError on anything that is not its shape."""
    try:
        parsed = json.loads(body)
    except json.JSONDecodeError as error:
        raise ValueError(f"registry is not valid JSON: {error}") from error
    if not isinstance(parsed, dict) or not parsed:
        raise ValueError("registry has no top-level provider map")
    if "anthropic" not in parsed:
        raise ValueError('registry has no "anthropic" provider')
    return parsed


def cox_effort_for(reasoning_options: Any) -> list[str] | None:
    """Maps a models.dev `reasoning_options` list to cox effort names, or None for a shape this does not know.

    An `effort` entry's values map low, medium and high to themselves and xhigh or max to xhigh; `none` and
    `minimal` are not cox efforts. A `toggle` with no `effort` entry means every effort. Anything else (missing,
    empty, `budget_tokens`) is not recognised, so the caller keeps what the row has.
    """
    if not isinstance(reasoning_options, list) or not reasoning_options:
        return None
    by_type = {entry.get("type"): entry for entry in reasoning_options if isinstance(entry, dict)}
    effort = by_type.get("effort")
    if effort is not None:
        values = set(effort.get("values") or [])
        if "max" in values:
            values.add("xhigh")
        return [name for name in EFFORTS if name in values] or None
    if "toggle" in by_type:
        return list(EFFORTS)
    return None


def refresh_model(row: dict[str, Any], dev_row: dict[str, Any], names_only: bool, report: list[str]) -> dict[str, Any]:
    """Returns [row] with what models.dev says about it: the name, and unless [names_only] the window, efforts and
    whether it takes images. A value models.dev does not give keeps the row's own."""
    row = dict(row)
    name = dev_row.get("name")
    if isinstance(name, str) and name.strip():
        row["display_name"] = name.strip()
    if names_only:
        return row
    context = (dev_row.get("limit") or {}).get("context")
    if is_int(context):
        row["context_window"] = context
    efforts = cox_effort_for(dev_row.get("reasoning_options"))
    if efforts is None:
        report.append(
            f"models.json: [providers.{row['section']}] `{row['id']}` reasoning_options shape not recognised, "
            "efforts kept"
        )
    else:
        row["efforts"] = efforts
    modalities = dev_row.get("modalities")
    inputs = modalities.get("input") if isinstance(modalities, dict) else None
    if isinstance(inputs, list):
        row["images"] = "image" in inputs
    return row


def dev_row_for(section: str, model_id: str, registry: dict[str, Any]) -> dict[str, Any] | None:
    """Returns the models.dev entry of [model_id] under the provider [section] maps to, if it has one."""
    dev_id = PROVIDER_TO_MODELS_DEV.get(section)
    provider = registry.get(dev_id) if dev_id is not None else None
    if not isinstance(provider, dict):
        return None
    return (provider.get("models") or {}).get(model_id)


def refresh_models(models: Rows, registry: dict[str, Any], names_only: bool, report: list[str]) -> Rows:
    """Returns the model rows with what models.dev says about each; reports every row it cannot refresh."""
    wanted = {PROVIDER_TO_MODELS_DEV[row["section"]] for row in models if row["section"] in PROVIDER_TO_MODELS_DEV}
    report += [
        f"models.json: models.dev has no provider `{dev_id}`, its sections are kept"
        for dev_id in sorted(wanted - set(registry))
    ]
    refreshed = []
    for row in models:
        dev_id = PROVIDER_TO_MODELS_DEV.get(row["section"])
        dev_row = dev_row_for(row["section"], row["id"], registry)
        if dev_row is None and dev_id in registry:
            report.append(
                f"models.json: [providers.{row['section']}] `{row['id']}` not found on models.dev (`{dev_id}`), kept"
            )
        refreshed.append(row if dev_row is None else refresh_model(row, dev_row, names_only, report))
    return refreshed


def refresh_price(
    row: dict[str, Any], section: str, dev_row: dict[str, Any], today: str, report: list[str]
) -> dict[str, Any]:
    """Returns [row] with models.dev's rates. Anthropic's own rows are only compared: they were read from Anthropic's
    pricing page, which outranks a mirror. A row whose rates already match keeps its date and source."""
    cost = dev_row.get("cost") or {}
    new = tuple(float(cost.get(key, 0.0)) for key in RATE_KEYS)
    old = tuple(float(row[key]) for key in RATE_KEYS)
    if not any(abs(a - b) > RATE_TOLERANCE for a, b in zip(old, new)):
        return row
    if section == "anthropic":
        report.append(
            f"prices.json: `{row['id']}` differs from models.dev (file {old}; models.dev {new}), "
            "kept the vendor-page numbers; re-verify them against the pricing page by hand"
        )
        return row
    return row | dict(zip(RATE_KEYS, new)) | {"verified_on": today, "source_url": MODELS_DEV_SOURCE}


def refresh_prices(prices: Rows, models: Rows, registry: dict[str, Any], today: str, report: list[str]) -> Rows:
    """Returns the price rows with models.dev's rates, found through the sections that list each id."""
    sections: dict[str, list[str]] = {}
    for model in models:
        sections.setdefault(model["id"], []).append(model["section"])
    refreshed = []
    for row in prices:
        found = [
            (section, dev_row)
            for section in sections.get(row["id"], [])
            if (dev_row := dev_row_for(section, row["id"], registry)) is not None
        ]
        if found:
            refreshed.append(refresh_price(row, *found[0], today, report))
        else:
            report.append(f"prices.json: `{row['id']}` not found on models.dev, kept")
            refreshed.append(row)
    return refreshed


def from_models_dev(
    models: Rows,
    prices: Rows,
    body: bytes,
    *,
    today: str,
    names_only: bool = False,
    report: list[str],
) -> tuple[Rows, Rows]:
    """Returns the rows refreshed from a models.dev registry; [names_only] takes only the display names."""
    registry = validate_registry(body)
    new_prices = prices if names_only else refresh_prices(prices, models, registry, today, report)
    return refresh_models(models, registry, names_only, report), new_prices


def main(argv: list[str], root: Path = ROOT, today: str | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    source = parser.add_mutually_exclusive_group()
    source.add_argument("--check", action="store_true", help="report problems instead of writing")
    source.add_argument("--archive", type=Path, help="a checkout of the archive to take the rows from")
    source.add_argument("--models-dev", type=Path, help="a saved https://models.dev/api.json to refresh the rows from")
    parser.add_argument("--names-only", action="store_true", help="with --models-dev: take only the display names")
    arguments = parser.parse_args(argv)
    directory = root / DATA

    if arguments.check:
        found = check(directory)
        for problem in found:
            sys.stderr.write(f"{DATA / problem}\n")
        if found:
            sys.stderr.write("\nModel data is malformed or out of date. Run: mise run models:gen\n")
            return 1
        return 0

    report: list[str] = []
    try:
        if arguments.archive is not None:
            models, prices = from_archive(arguments.archive)
        else:
            models, prices = read(directory)
            if arguments.models_dev is not None:
                models, prices = from_models_dev(
                    models,
                    prices,
                    arguments.models_dev.read_bytes(),
                    today=today or date.today().isoformat(),
                    names_only=arguments.names_only,
                    report=report,
                )
        changed = write(directory, models, prices)
    except (OSError, ValueError) as error:
        sys.stderr.write(f"{error}\n")
        return 1
    for line in report:
        print(line)
    for name in changed:
        print(f"updated {DATA / name}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
