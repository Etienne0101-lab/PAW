package com.ecogreen.paw.core

/**
 * GBNF grammars for llama.cpp grammar-guided decoding
 * (llama_sampler_init_grammar). The sampler masks logits so only
 * grammar-valid tokens can be sampled: invalid OpenUI/JSON becomes
 * structurally impossible on-device, not merely discouraged by prompt.
 */
object Grammar {
    /** OpenUI Lang grammar generated from the component registry allowlist. */
    fun openUi(): String {
        val components = ComponentRegistry.specs.joinToString(" | ") { "\"${it.name}\"" }
        return """
            root ::= "root = " call ("\n" stmt)* "\n"?
            stmt ::= ident " = " expr
            expr ::= call | string | number | bool | array | ident
            call ::= component "(" args? ")"
            component ::= $components
            args ::= expr (", " expr)*
            array ::= "[" (expr (", " expr)*)? "]"
            ident ::= [a-zA-Z_] [a-zA-Z0-9_]*
            bool ::= "true" | "false"
            number ::= "-"? [0-9]+ ("." [0-9]+)?
            string ::= "\"" ([^"\\\n] | "\\" ["\\/bfnrt])* "\""
        """.trimIndent()
    }

    /** Strict JSON grammar (llama.cpp canonical shape). */
    fun json(): String = """
        root ::= object
        value ::= object | array | string | number | ("true" | "false" | "null")
        object ::= "{" ws (string ":" ws value ("," ws string ":" ws value)*)? "}" ws
        array ::= "[" ws (value ("," ws value)*)? "]" ws
        string ::= "\"" ([^"\\\n] | "\\" (["\\/bfnrt] | "u" [0-9a-fA-F] [0-9a-fA-F] [0-9a-fA-F] [0-9a-fA-F]))* "\"" ws
        number ::= ("-"? [0-9]+) ("." [0-9]+)? ([eE] [-+]? [0-9]+)? ws
        ws ::= [ \t\n]*
    """.trimIndent()

    /** Tool-call grammar: only registered tool names are samplable. */
    fun toolCall(toolNames: List<String>): String {
        val names = toolNames.joinToString(" | ") { "\"$it\"" }
        return """
            root ::= "[TOOL:" tool " " arg "]"
            tool ::= $names
            arg ::= [^\]\n]*
        """.trimIndent()
    }
}
