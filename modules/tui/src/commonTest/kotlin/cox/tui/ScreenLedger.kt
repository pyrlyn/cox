package cox.tui

/** Where an archive screen snapshot stands in K6 (k6-tui.md, "The exit check is a ledger"). */
sealed interface LedgerEntry {
    /** A test of `:tui` draws the same scene at the same size and compares it with the snapshot. */
    data class Drawn(
        val test: String,
    ) : LedgerEntry

    /**
     * A test draws the same scene and asserts cox's own output, which differs from the snapshot only where the archive
     * was wrong and the creator decided not to repeat it; [reason] says what and who decided.
     */
    data class Corrected(
        val test: String,
        val reason: String,
    ) : LedgerEntry

    /** The snapshot shows a feature a later milestone brings. */
    data class Deferred(
        val milestone: String,
        val reason: String,
    ) : LedgerEntry
}

/**
 * Every snapshot under `fixtures/tui`, keyed by its path there. Listing each one, rather than treating the rest as not
 * drawn, is what makes a snapshot imported later fail [ScreenLedgerTest] until someone places it.
 */
object ScreenLedger {
    private const val SUBAGENTS = "subagents"

    /**
     * Why the linked-span snapshot differs: ratatui let the archive write the escape into the link's first cell, while
     * tessera writes OSC 8 around the run when it flushes, so the cells never hold it.
     */
    const val OSC8_AT_FLUSH = "tessera writes OSC 8 around the run when it flushes; decided by Ivan on 2026-12-05"

    private fun k8(
        reason: String,
        vararg paths: String,
    ) = paths.map { it to LedgerEntry.Deferred("K8", reason) }

    /** Why a [LedgerEntry.Corrected] entry differs: the status row's fit (k6-tui.md, Differences from the archive). */
    const val BYTES_NOT_CELLS = "the archive counted bytes, not cells; decided by Ivan on 2026-12-04"

    private fun drawn(
        test: String,
        vararg paths: String,
    ) = paths.map { it to LedgerEntry.Drawn(test) }

    private fun corrected(
        test: String,
        vararg paths: String,
    ) = paths.map { it to LedgerEntry.Corrected(test, BYTES_NOT_CELLS) }

    private fun linkedAtFlush(test: String) =
        listOf(
            "unit/cox_tui__plugin_ui__tests__linked_span_with_osc8.snap" to LedgerEntry.Corrected(test, OSC8_AT_FLUSH),
        )

    private fun cells(vararg names: String) = names.map { "it/it__cells__$it.snap" }.toTypedArray()

    private fun screens(vararg names: String) = names.map { "screens/screenshots__screen_$it.snap" }.toTypedArray()

    val drawn: Map<String, LedgerEntry.Drawn> =
        (
            drawn(
                "CellsTest",
                *cells(
                    "cell_user_lists_attachments",
                    "cell_assistant_renders_markdown_wrapped",
                    "cell_thinking_collapses_until_ctrl_t",
                    "cell_tool_folds_output_and_hints_expand",
                    "cell_tool_running_shows_spinner_and_elapsed",
                    "reduced_motion_spinner_is_static",
                    "table_falls_back_to_records_at_50_columns",
                    "cell_notice_error_and_summary",
                ),
            ) +
                drawn(
                    "CardsTest",
                    *cells(
                        "card_pending",
                        "card_ok_folded",
                        "card_error_unfolded",
                        "tsx_read_is_highlighted",
                        "dockerfile_read_is_highlighted",
                    ),
                ) +
                drawn("FramesTest.composerMultiline", "it/it__frames__composer_multiline.snap") +
                drawn("ViewScreensTest.backtabCyclesModes", "it/it__keys__backtab_cycles_modes.snap") +
                drawn(
                    "ListsTest",
                    "it/it__keys__history_picker_lists_other_sessions_after_current.snap",
                    "it/it__sessions__sessions_command_lists_the_preloaded_rows_snapshot.snap",
                    "it/it__tasks__tasks_list_shows_two_running_tasks.snap",
                ) +
                drawn("StatusLineTest.afterTwoTurns", "it/it__status__status_line_after_two_turns.snap") +
                drawn(
                    "StatusScreensTest",
                    "it/it__status__status_line_shows_the_session_title_and_rename_submits_it.snap",
                    "it/it__status__status_wide_160.snap",
                    "it/it__status__status_narrow_60.snap",
                ) +
                drawn(
                    "ViewScreensTest",
                    "unit/cox_tui__banner__tests__banner_danger_full_access.snap",
                    "unit/cox_tui__status__tests__status_script_row_is_drawn_above_the_status_line.snap",
                    "unit/cox_tui__status__tests__ctx_share_dark.snap",
                    "unit/cox_tui__status__tests__ctx_share_light.snap",
                    "unit/cox_tui__status__tests__ctx_share_no_color.snap",
                    "unit/cox_tui__view__tests__queue_renders_above_composer.snap",
                ) +
                drawn(
                    "DiffViewTest",
                    "it/it__diff__side_by_side_at_140_columns.snap",
                    *screens("diff_view_side_by_side_on_a_wide_terminal"),
                ) +
                drawn(
                    "DiffViewKeysTest.wordDiffHighlightsChangedWords",
                    "it/it__diff__word_diff_highlights_changed_words.snap",
                ) +
                drawn("RewindTest.rewindTimelineSnapshot", "it/it__rewind__rewind_timeline_snapshot.snap") +
                drawn(
                    "ModalScreensTest",
                    "it/it__approval__diff_two_files.snap",
                    "unit/cox_tui__modal__tests__question_modal_labels_mcp_server.snap",
                ) +
                drawn(
                    "AgentsTest.agentsOverlayListsOneRowPerCard",
                    "it/it__agents__agents_overlay_lists_one_row_per_card.snap",
                ) +
                drawn(
                    "OverlayScreensTest",
                    "it/it__agents__agents_overlay_list.snap",
                    "it/it__agents__agents_overlay_rollout.snap",
                    "unit/cox_tui__theme_editor__tests__theme_editor_dark.snap",
                    "unit/cox_tui__theme_editor__tests__theme_editor_ascii.snap",
                ) +
                drawn(
                    "PickerScreensTest",
                    "it/it__frames__composer_at_mention_open.snap",
                    "it/it__frames__composer_slash_palette.snap",
                    "unit/cox_tui__picker__tests__picker_sessions_snapshot_nests_children.snap",
                    "unit/cox_tui__picker__tests__picker_themes_snapshot.snap",
                ) +
                drawn(
                    "PluginWidgetsTest",
                    "unit/cox_tui__plugin_ui__tests__every_widget_kind_dark.snap",
                    "unit/cox_tui__plugin_ui__tests__every_widget_kind_light.snap",
                    "unit/cox_tui__plugin_ui__tests__every_widget_kind_no_color.snap",
                    "unit/cox_tui__plugin_ui__tests__linked_span_without_osc8.snap",
                    "unit/cox_tui__plugin_ui__tests__image_alt.snap",
                ) +
                drawn(
                    "PluginScreensTest",
                    "unit/cox_tui__item_render__tests__plugin_rendered.snap",
                    "unit/cox_tui__item_render__tests__fallback_after_timeout.snap",
                    "unit/cox_tui__status__tests__plugin_segments_wide.snap",
                    "unit/cox_tui__view__tests__plugin_panel_open_and_closed.snap",
                    "unit/cox_tui__view__tests__plugin_overlay_snapshot.snap",
                ) +
                drawn(
                    "PluginModalScreensTest",
                    "unit/cox_tui__modal__tests__new_plugin_grant_snapshot.snap",
                    "unit/cox_tui__modal__tests__widened_plugin_grant_shows_the_diff.snap",
                    "unit/cox_tui__modal__tests__project_plugin_grant_shows_its_repository.snap",
                    "unit/cox_tui__modal__tests__plugin_remove_confirm_snapshot.snap",
                    "unit/cox_tui__picker__tests__picker_plugin_lang_snapshot.snap",
                )
        ).toMap()

    /** Every one of these differs from its snapshot only in the status row, which keeps the segments that fit. */
    val corrected: Map<String, LedgerEntry.Corrected> =
        (
            corrected(
                "ScreensTest",
                *screens(
                    "fresh_session_with_a_prompt_typed",
                    "streaming_reply_after_a_read_tool",
                    "finished_turn_with_thinking_collapsed_and_a_follow_up",
                    "todo_panel_after_the_todo_tool",
                    "running_bash_tool_with_background_tasks",
                    "security_banner_warning_and_error",
                    "light_theme_reply",
                    "help_overlay",
                    "queued_messages_above_the_composer",
                ),
            ) +
                corrected("ToolCardScreensTest", *screens("tool_card_pending", "tool_card_folded", "tool_card_error")) +
                corrected(
                    "FramesTest",
                    "it/it__frames__daltonized_dark.snap",
                    "it/it__frames__daltonized_light.snap",
                    "it/it__frames__frame_after_one_turn_replays_events.snap",
                    "it/it__frames__frame_empty_session.snap",
                    "it/it__frames__frame_mono_theme_renders_notices_and_a_tool_card.snap",
                ) +
                corrected(
                    "StatusScreensTest",
                    "it/it__status__status_mid_100.snap",
                    "it/it__status__command_todo_shows_the_panel_from_the_tool_output.snap",
                ) +
                corrected(
                    "ViewScreensTest",
                    "it/it__sanitize__sanitize_frame_shows_markers_when_verbose.snap",
                    "unit/cox_tui__view__tests__help_overlay_snapshot.snap",
                    "unit/cox_tui__view__tests__placeholder_hints_follow_context.snap",
                ) +
                corrected(
                    "DiffViewTest",
                    "it/it__diff__diff_view_shows_a_two_file_patch_as_two_headed_blocks.snap",
                    "it/it__diff__stacked_at_80_columns.snap",
                    *screens("git_diff_view"),
                ) +
                corrected("RewindScreenTest", *screens("rewind_timeline")) +
                corrected(
                    "ModalScreensTest",
                    "it/it__approval__modal_bash_approval.snap",
                    "it/it__approval__modal_edit_approval_shows_the_proposed_diff.snap",
                    "it/it__question__modal_question_with_options.snap",
                ) +
                corrected("ModalShotsTest", *screens("bash_approval_modal", "question_modal")) +
                corrected(
                    "OverlayScreensTest.contextOverlayInEachTheme",
                    "unit/cox_tui__view__tests__context_overlay_dark.snap",
                    "unit/cox_tui__view__tests__context_overlay_light.snap",
                    "unit/cox_tui__view__tests__context_overlay_no_color.snap",
                ) +
                corrected(
                    "PickerScreensTest",
                    *screens("file_picker_on_at_mention", "slash_command_palette", "theme_picker_over_the_built_ins"),
                ) +
                corrected(
                    "PluginScreensTest.pluginSegmentsDropFirstWhenNarrow",
                    "unit/cox_tui__status__tests__plugin_segments_drop_first_when_narrow.snap",
                ) +
                linkedAtFlush("PluginWidgetsTest.aLinkedSpanLinksItsCellsWithOsc8")
        ).toMap()

    val deferred: Map<String, LedgerEntry.Deferred> =
        (
            k8(
                "architect and editor modes",
                "unit/cox_tui__commands__tests__mode_command_is_listed_in_help.snap",
                "unit/cox_tui__status__tests__status_line_shows_architect_badge.snap",
            ) +
                k8(
                    SUBAGENTS,
                    "it/it__cells__cell_task_message_labels_the_speaker_and_direction.snap",
                    "it/it__approval__approval_modal_shows_source_agent.snap",
                    "it/it__question__ask_user_surface_shows_which_agent_is_asking.snap",
                    "unit/cox_tui__picker__tests__at_picker_lists_agents_first.snap",
                    "it/it__agents__task_message_adds_a_last_message_line_to_the_agents_card.snap",
                ) +
                k8("/refine", "unit/cox_tui__view__tests__refine_review_snapshot.snap") +
                k8("worktrees", "it/it__agents__agents_overlay_shows_worktree.snap") +
                listOf(
                    "unit/cox_tui__voice__tests__voice_recording_status_row.snap" to
                        LedgerEntry.Deferred("K10", "voice"),
                )
        ).toMap()

    /** The entry for [path], or `null` when the ledger does not place it. */
    fun entry(path: String): LedgerEntry? = drawn[path] ?: corrected[path] ?: deferred[path]
}
