package cox.tui

/** The archive's `vim_key_table` cases, grouped as its comments group them. */
object VimCases {
    data class Case(
        val name: String,
        val start: String,
        val keys: String,
        val text: String,
        val cursor: Pos,
        val mode: VimMode = VimMode.Normal,
    )

    private fun case(
        name: String,
        start: String,
        keys: String,
        text: String,
        cursor: Pair<Int, Int>,
    ) = Case(name, start, keys, text, Pos(cursor.first, cursor.second))

    val motionsAndOperators: List<Case> =
        listOf(
            // Motions with counts.
            case("w_b_e_with_counts", "one two three four", "02we2b", "one two three four", 0 to 4),
            case("caret_and_zero", "   indented", "0^", "   indented", 0 to 3),
            case("gg_and_count_g", "a\nb\nc", "gg2G", "a\nb\nc", 1 to 0),
            case("g_to_last_line", "a\nb\nc", "ggG", "a\nb\nc", 2 to 0),
            case("hjkl_with_counts", "abcdef\nabcdef\nabcdef", "2k3hj2l", "abcdef\nabcdef\nabcdef", 1 to 5),
            // Operators over motions, doubled operators, put, x/X, undo/redo.
            case("d_count_w", "one two three", "0d2w", "three", 0 to 0),
            case("dw_stops_at_line_end", "one two\nthree", "ggwdw", "one \nthree", 0 to 4),
            case("de_is_inclusive", "one two three", "0de", " two three", 0 to 0),
            case("d_dollar", "one two three", "0wd$", "one ", 0 to 4),
            case("cw_changes_to_word_end", "one two three", "0cwONE⎋", "ONE two three", 0 to 3),
            case("cc_changes_the_line", "one\ntwo\nthree", "ggjccX⎋", "one\nX\nthree", 1 to 1),
            case("dj_is_linewise", "a\nb\nc", "ggdj", "c", 0 to 0),
            case("dgg_is_linewise", "a\nb\nc", "kdgg", "c", 0 to 0),
            case("yy_big_p_puts_above", "one\ntwo", "ggyyjP", "one\none\ntwo", 1 to 0),
            case("yw_big_p_is_charwise", "one two", "0ywP", "one one two", 0 to 4),
            case("x_and_big_x_with_counts", "abcdef", "03x\$X", "de", 0 to 2),
            // The cursor lands where tui-textarea's history put it, not on the edit's start as in vim.
            case("u_undoes_an_operator", "one two three", "0dwdwu", "two three", 0 to 4),
            case("u_undoes_an_insert_run", "one", "aXYZ⎋u", "one", 0 to 3),
            case("ctrl_r_redoes", "one two three", "0dwu↻", "two three", 0 to 0),
            // `Esc` in normal mode changes nothing and cancels a pending operator.
            case("esc_in_normal_is_a_no_op", "abc", "0⎋⎋d⎋x", "bc", 0 to 0),
        )

    val textObjects: List<Case> =
        listOf(
            case("diw", "one two three", "0wdiw", "one  three", 0 to 4),
            case("daw", "one two three", "0wdaw", "one three", 0 to 4),
            case("ci_double_quote", "say \"hi there\" now", "0ci\"bye⎋", "say \"bye\" now", 0 to 8),
            case("da_single_quote", "x 'a b' y", "0da'", "x  y", 0 to 2),
            case("di_paren_nested", "f(a, (b), c)", "0wdi(", "f()", 0 to 2),
            case("ca_paren", "f(a) + g", "0wca(X⎋", "fX + g", 0 to 2),
            case("da_bracket", "x [1, [2]] y", "0wda[", "x  y", 0 to 2),
            case("ci_bracket", "[a, b]", "0ci[z⎋", "[z]", 0 to 2),
            case("di_brace_spans_lines", "f {\n  body\n}", "ggjdi{", "f {}", 0 to 3),
            case("da_brace", "{x} y", "0da{", " y", 0 to 0),
            case("di_single_quote", "'abc'", "0di'", "''", 0 to 1),
            case("da_double_quote", "a \"b\" c", "0da\"", "a  c", 0 to 2),
        )

    val visual: List<Case> =
        listOf(
            case("v_d_is_inclusive", "one two three", "0vlld", " two three", 0 to 0),
            case("v_y_then_put", "one two three", "0wvey0P", "twoone two three", 0 to 3),
            case("v_c_inserts", "one two three", "0vecX⎋", "X two three", 0 to 1),
            case("v_text_object", "one two three", "0wviwd", "one  three", 0 to 4),
            case("big_v_d_takes_lines", "a\nb\nc", "ggVjd", "c", 0 to 0),
            case("big_v_y_then_p", "a\nb", "ggVyjp", "a\nb\na", 2 to 0),
            Case("v_mode_shows", "abc", "0vl", "abc", Pos(0, 1), VimMode.Visual),
            Case("big_v_mode_shows", "abc", "0V", "abc", Pos(0, 0), VimMode.VisualLine),
            case("esc_leaves_visual", "abc", "0vl⎋", "abc", 0 to 1),
        )
}
