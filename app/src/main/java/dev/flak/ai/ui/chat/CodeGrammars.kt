package dev.flak.ai.ui.chat

import io.noties.prism4j.GrammarLocator
import io.noties.prism4j.GrammarUtils
import io.noties.prism4j.Prism4j
import io.noties.prism4j.Prism4j.grammar
import io.noties.prism4j.Prism4j.pattern
import io.noties.prism4j.Prism4j.token
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern
import java.util.regex.Pattern.MULTILINE
import java.util.regex.Pattern.compile

/**
 * The languages a code block is coloured in (the user, 2026-10-30: «зроби підсвітку синтаксису коду в блоці»). The bundled
 * grammars ([bundled]) knew no shell, PHP, TypeScript or Rust, and only their own names: a reply's «```bash» or «```py» script
 * was one colour. This adds those four and the names models write for the bundled ones. Colours stay the theme's
 * (Darkula / Default), foreground only.
 */
class CodeGrammars(private val bundled: GrammarLocator) : GrammarLocator {
    private val own = ConcurrentHashMap<String, Prism4j.Grammar>()

    override fun grammar(prism4j: Prism4j, language: String): Prism4j.Grammar? {
        val name = canonical(language) ?: return null
        return when (name) {
            in OWN -> own[name] ?: create(prism4j, name).also { own[name] = it }
            else -> bundled.grammar(prism4j, name)
        }
    }

    override fun languages(): Set<String> = bundled.languages() + OWN

    private fun create(prism4j: Prism4j, name: String): Prism4j.Grammar = when (name) {
        "bash" -> bash()
        "php" -> php(prism4j)
        "typescript" -> typescript(prism4j)
        else -> rust()
    }

    companion object {
        private val OWN = setOf("bash", "php", "typescript", "rust")

        /** What models write after the fence, as the grammar it means. */
        private val ALIASES = mapOf(
            "sh" to "bash", "shell" to "bash", "zsh" to "bash", "console" to "bash", "shellsession" to "bash", "terminal" to "bash",
            "ps" to "bash", "dockerfile" to "bash", "docker" to "bash", "ini" to "bash", "conf" to "bash", "nginx" to "bash", "apache" to "bash", "env" to "bash",
            "ts" to "typescript", "tsx" to "typescript", "jsx" to "javascript", "js" to "javascript", "mjs" to "javascript", "node" to "javascript",
            "rs" to "rust", "py" to "python", "python3" to "python", "kt" to "kotlin", "kts" to "kotlin",
            "html" to "markup", "xml" to "markup", "svg" to "markup", "htm" to "markup", "vue" to "markup",
            "yml" to "yaml", "golang" to "go", "cs" to "csharp", "c#" to "csharp", "c++" to "cpp", "h" to "c", "hpp" to "cpp", "cc" to "cpp",
            "jsonc" to "json", "json5" to "json", "md" to "markdown", "make" to "makefile", "mysql" to "sql", "postgresql" to "sql", "postgres" to "sql", "sqlite" to "sql",
            "gradle" to "groovy", "scss" to "css", "less" to "css",
        )

        internal fun canonical(language: String): String? =
            language.trim().lowercase().takeIf { it.isNotEmpty() }?.let { ALIASES[it] ?: it }

        private fun t(name: String, regex: String, lookbehind: Boolean = false, greedy: Boolean = false, flags: Int = 0, inside: Prism4j.Grammar? = null) =
            token(name, pattern(compile(regex, flags), lookbehind, greedy, null, inside))

        private fun bash(): Prism4j.Grammar {
            val variable = t("variable", "\\$(?:\\w+|\\{[^}]+\\}|[#?*!@$0-9-])")
            return grammar(
                "bash",
                t("comment", "^#!.*", greedy = true, flags = MULTILINE),
                t("comment", "(^|[^\"{\\\\$\\w])#.*", lookbehind = true, flags = MULTILINE),
                t("string", "\"(?:\\\\[\\s\\S]|\\$\\([^)]+\\)|`[^`]+`|[^\"\\\\])*\"", greedy = true, inside = grammar("inside", variable)),
                t("string", "'[^']*'", greedy = true),
                t("variable", "\\$\\((?:[^()]|\\([^()]*\\))*\\)|\\$(?:\\w+|\\{[^}]+\\}|[#?*!@$0-9-])"),
                t("keyword", "(^|[\\s;|&(])(?:if|then|else|elif|fi|for|while|until|do|done|case|esac|in|function|select|return|local|export|declare|readonly|unset|shift|source|exit|break|continue|trap)(?=$|[\\s;|&)])", lookbehind = true, flags = MULTILINE),
                t("function", "(^|[\\s;|&(])(?:sudo|echo|printf|cd|ls|cat|grep|egrep|sed|awk|cut|sort|uniq|head|tail|find|xargs|curl|wget|chmod|chown|mkdir|rm|cp|mv|ln|touch|tar|gzip|unzip|ssh|scp|rsync|git|docker|kubectl|systemctl|service|journalctl|apt|apt-get|yum|dnf|brew|pip|pip3|npm|npx|yarn|node|python|python3|php|php-fpm|composer|make|test|read|eval|exec|set|kill|ps|top|df|du|tee|wc|tr|date|sleep|which|env|openssl|nginx|apachectl|apache2ctl)(?=$|[\\s;|&)])", lookbehind = true, flags = MULTILINE),
                t("boolean", "\\b(?:true|false)\\b"),
                t("number", "(^|[\\s=:(])-?\\d+(?:\\.\\d+)*\\b", lookbehind = true),
                t("operator", "&&|\\|\\||[<>]=?|==|!=|=~|\\||>>|<<"),
                t("punctuation", "[\\[\\]{}();]"),
            )
        }

        private fun php(prism4j: Prism4j): Prism4j.Grammar {
            val php = GrammarUtils.extend(
                GrammarUtils.require(prism4j, "clike"), "php",
                t("keyword", "\\b(?:__halt_compiler|abstract|and|array|as|break|callable|case|catch|class|clone|const|continue|declare|default|die|do|echo|else|elseif|empty|enddeclare|endfor|endforeach|endif|endswitch|endwhile|enum|eval|exit|extends|final|finally|fn|for|foreach|function|global|goto|if|implements|include|include_once|instanceof|insteadof|interface|isset|list|match|namespace|new|or|print|private|protected|public|readonly|require|require_once|return|static|switch|throw|trait|try|unset|use|var|while|xor|yield)\\b", flags = Pattern.CASE_INSENSITIVE),
                t("boolean", "\\b(?:false|true|null)\\b", flags = Pattern.CASE_INSENSITIVE),
                t("constant", "\\b[A-Z_][A-Z0-9_]*\\b"),
                t("comment", "(^|[^\\\\])(?:/\\*[\\s\\S]*?\\*/|(?://|#(?!\\[)).*)", lookbehind = true),
            )
            GrammarUtils.insertBeforeToken(
                php, "string",
                t("important", "<\\?(?:php|=)?|\\?>", flags = Pattern.CASE_INSENSITIVE),
                t("variable", "\\$+(?:\\w+\\b|(?=\\{))"),
            )
            return php
        }

        private fun typescript(prism4j: Prism4j): Prism4j.Grammar {
            val ts = GrammarUtils.extend(
                GrammarUtils.require(prism4j, "javascript"), "typescript",
                t("keyword", "\\b(?:abstract|as|asserts|async|await|break|case|catch|class|const|constructor|continue|debugger|declare|default|delete|do|else|enum|export|extends|finally|for|from|function|get|if|implements|import|in|infer|instanceof|interface|is|keyof|let|module|namespace|new|null|of|package|private|protected|public|readonly|return|require|satisfies|set|static|super|switch|this|throw|try|type|typeof|undefined|var|void|while|with|yield)\\b"),
            )
            GrammarUtils.insertBeforeToken(ts, "keyword", t("builtin", "\\b(?:string|Function|any|number|boolean|Array|symbol|console|Promise|unknown|never|object|bigint|Record|Partial|Readonly)\\b"))
            return ts
        }

        private fun rust(): Prism4j.Grammar = grammar(
            "rust",
            t("comment", "(^|[^\\\\])(?:/\\*[\\s\\S]*?\\*/|//.*)", lookbehind = true),
            t("string", "b?r(#*)\"(?:[^\"]|\"(?!\\1))*\"\\1|b?\"(?:\\\\[\\s\\S]|[^\\\\\"])*\"", greedy = true),
            t("char", "b?'(?:\\\\(?:x[0-7][\\da-fA-F]|u\\{(?:[\\da-fA-F]_*){1,6}\\}|.)|[^\\\\\\r\\n\\t'])'", greedy = true),
            t("annotation", "#!?\\[(?:[^\\[\\]\"]|\"(?:\\\\[\\s\\S]|[^\\\\\"])*\")*\\]", greedy = true),
            t("symbol", "'\\w+\\b"),
            t("keyword", "\\b(?:as|async|await|break|const|continue|crate|dyn|else|enum|extern|fn|for|if|impl|in|let|loop|match|mod|move|mut|pub|ref|return|self|Self|static|struct|super|trait|type|unsafe|use|where|while)\\b"),
            t("builtin", "\\b(?:bool|char|f32|f64|i8|i16|i32|i64|i128|isize|str|String|u8|u16|u32|u64|u128|usize|Vec|Option|Result|Box|Some|None|Ok|Err)\\b"),
            t("function", "\\b[a-z_]\\w*(?=\\s*(?:::\\s*<|\\())"),
            t("function", "\\b\\w+!"),
            t("boolean", "\\b(?:false|true)\\b"),
            t("number", "\\b(?:0x[\\dA-Fa-f](?:_?[\\dA-Fa-f])*|0o[0-7](?:_?[0-7])*|0b[01](?:_?[01])*|(?:\\d(?:_?\\d)*)?\\.?\\d(?:_?\\d)*(?:[Ee][+-]?\\d+)?)(?:_?(?:[iu](?:8|16|32|64|size)?|f32|f64))?\\b"),
            t("operator", "[-+*/%!^]=?|=[=>]?|&[&=]?|\\|[|=]?|<<?=?|>>?=?|[@?]"),
            t("punctuation", "->|\\.\\.=|\\.{1,3}|::|[{}\\[\\];(),:]"),
        )
    }
}
