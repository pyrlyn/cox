package cox.pluginhost

/**
 * Small modules for the host's failure paths, written in WebAssembly text and compiled with `wasm-tools parse`
 * 1.263.0, then `wasm-tools strip --all`. Each constant's text is in its comment.
 */
internal object GuestModules {
    /**
     * One export per way a call can end, beside an echoing `cox_init`; `host` passes its input block to `cox_kv_get`
     * and outputs the reply.
     *
     * ```wat
     * (module
     *   (import "extism:host/env" "alloc" (func $alloc (param i64) (result i64)))
     *   (import "extism:host/env" "length" (func $length (param i64) (result i64)))
     *   (import "extism:host/env" "store_u8" (func $store (param i64 i32)))
     *   (import "extism:host/env" "input_offset" (func $input_offset (result i64)))
     *   (import "extism:host/env" "input_length" (func $input_length (result i64)))
     *   (import "extism:host/env" "input_load_u8" (func $input_load (param i64) (result i32)))
     *   (import "extism:host/env" "output_set" (func $output_set (param i64 i64)))
     *   (import "extism:host/env" "error_set" (func $error_set (param i64)))
     *   (import "cox:host/v1" "cox_kv_get" (func $kv_get (param i64) (result i64)))
     *   (memory (export "memory") 1)
     *   (data (i32.const 0) "it broke")
     *   (func (export "cox_init") (result i32) (local $n i64) (local $off i64) (local $i i64)
     *     (local.set $n (call $input_length))
     *     (local.set $off (call $alloc (local.get $n)))
     *     (block $done (loop $copy
     *       (br_if $done (i64.ge_u (local.get $i) (local.get $n)))
     *       (call $store (i64.add (local.get $off) (local.get $i)) (call $input_load (local.get $i)))
     *       (local.set $i (i64.add (local.get $i) (i64.const 1)))
     *       (br $copy)))
     *     (call $output_set (local.get $off) (local.get $n))
     *     (i32.const 0))
     *   (func $broke (result i64) (local $off i64) (local $i i64)
     *     (local.set $off (call $alloc (i64.const 8)))
     *     (block $done (loop $copy
     *       (br_if $done (i64.ge_u (local.get $i) (i64.const 8)))
     *       (call $store (i64.add (local.get $off) (local.get $i)) (i32.load8_u (i32.wrap_i64 (local.get $i))))
     *       (local.set $i (i64.add (local.get $i) (i64.const 1)))
     *       (br $copy)))
     *     (local.get $off))
     *   (func (export "trap") (result i32) (unreachable))
     *   (func (export "fail") (result i32) (call $error_set (call $broke)) (i32.const 1))
     *   (func (export "fail_quietly") (result i32) (call $error_set (call $broke)) (i32.const 0))
     *   (func (export "exit_code") (result i32) (i32.const 3))
     *   (func (export "spin") (result i32) (loop $l (br $l)) (i32.const 0))
     *   (func (export "grow") (result i32) (memory.grow (i32.const 1000)))
     *   (func (export "hog") (result i32) (drop (call $alloc (i64.const 1073741824))) (i32.const 0))
     *   (func (export "host") (result i32) (local $reply i64)
     *     (local.set $reply (call $kv_get (call $input_offset)))
     *     (call $output_set (local.get $reply) (call $length (local.get $reply)))
     *     (i32.const 0))
     *   (func (export "takes_a_parameter") (param i32) (result i32) (i32.const 0))
     *   (func (export "returns_i64") (result i64) (i64.const 0)))
     * ```
     */
    val FAILURES: ByteArray =
        (
            "0061736d0100000001260860017e017e60027e7f006000017e60017e017f60027e7e0060017e006000017f60017f017f" +
                "02fd01090f65787469736d3a686f73742f656e7605616c6c6f6300000f65787469736d3a686f73742f656e76066c656e" +
                "67746800000f65787469736d3a686f73742f656e760873746f72655f753800010f65787469736d3a686f73742f656e76" +
                "0c696e7075745f6f666673657400020f65787469736d3a686f73742f656e760c696e7075745f6c656e67746800020f65" +
                "787469736d3a686f73742f656e760d696e7075745f6c6f61645f753800030f65787469736d3a686f73742f656e760a6f" +
                "75747075745f73657400040f65787469736d3a686f73742f656e76096572726f725f73657400050b636f783a686f7374" +
                "2f76310a636f785f6b765f6765740000030d0c0602060606060606060607020503010001077b0c066d656d6f72790200" +
                "08636f785f696e697400090474726170000b046661696c000c0c6661696c5f71756965746c79000d09657869745f636f" +
                "6465000e047370696e000f0467726f77001003686f67001104686f737400121174616b65735f615f706172616d657465" +
                "7200130b72657475726e735f69363400140ac3010c3701037e1004210020001000210102400340200220005a0d012001" +
                "20027c200210051002200242017c21020c000b0b20012000100641000b2f01027e42081000210002400340200142085a" +
                "0d01200020017c2001a72d00001002200142017c21010c000b0b20000b0300000b0800100a100741010b0800100a1007" +
                "41000b040041030b090003400c000b41000b070041e80740000b0d0042808080800410001a41000b1401017e10031008" +
                "2100200020001001100641000b040041000b040042000b0b0e010041000b0869742062726f6b65"
        ).hexToByteArray()

    /**
     * A module without `cox_init`.
     *
     * ```wat
     * (module (func (export "cox_render") (result i32) (i32.const 0)))
     * ```
     */
    val NO_INIT: ByteArray =
        "0061736d010000000105016000017f03020100070e010a636f785f72656e64657200000a0601040041000b".hexToByteArray()

    /**
     * A module importing a name extism's kernel does not have.
     *
     * ```wat
     * (module
     *   (import "extism:host/env" "no_such_function" (func (param i64)))
     *   (func (export "cox_init") (result i32) (i32.const 0)))
     * ```
     */
    val UNKNOWN_KERNEL_IMPORT: ByteArray =
        (
            "0061736d0100000001090260017e006000017f0224010f65787469736d3a686f73742f656e76106e6f5f737563685f66" +
                "756e6374696f6e000003020101070c0108636f785f696e697400010a0601040041000b"
        ).hexToByteArray()

    /**
     * A wasip1 guest whose `cox_init` returns how many environment variables and arguments it sees.
     *
     * ```wat
     * (module
     *   (import "wasi_snapshot_preview1" "environ_sizes_get" (func $env_sizes (param i32 i32) (result i32)))
     *   (import "wasi_snapshot_preview1" "args_sizes_get" (func $args_sizes (param i32 i32) (result i32)))
     *   (memory (export "memory") 1)
     *   (func (export "cox_init") (result i32)
     *     (drop (call $env_sizes (i32.const 0) (i32.const 4)))
     *     (drop (call $args_sizes (i32.const 8) (i32.const 12)))
     *     (i32.add (i32.load (i32.const 0)) (i32.load (i32.const 8)))))
     * ```
     */
    val WASI: ByteArray =
        (
            "0061736d01000000010b0260027f7f017f6000017f02540216776173695f736e617073686f745f707265766965773111" +
                "656e7669726f6e5f73697a65735f676574000016776173695f736e617073686f745f70726576696577310e617267735f" +
                "73697a65735f6765740000030201010503010001071502066d656d6f7279020008636f785f696e697400020a1d011b00" +
                "4100410410001a4108410c10011a410028020041082802006a0b"
        ).hexToByteArray()

    /**
     * A module whose memory starts at 300 pages, over the default 16 MiB cap.
     *
     * ```wat
     * (module
     *   (memory (export "memory") 300)
     *   (func (export "cox_init") (result i32) (i32.const 0)))
     * ```
     */
    val BIG_MEMORY: ByteArray =
        (
            "0061736d010000000105016000017f0302010005040100ac02071502066d656d6f7279020008636f785f696e69740000" +
                "0a0601040041000b"
        ).hexToByteArray()
}
