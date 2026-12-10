package dev.flak.ai

import dev.flak.ai.domain.*
import dev.flak.ai.ui.chat.Segment
import dev.flak.ai.ui.chat.linkCitations
import dev.flak.ai.ui.chat.proseBlocks
import dev.flak.ai.ui.chat.segments
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ChatProtocolTest {
    @Test fun audioOnlyModelCannotLeakRawAudioTokensIntoChat() {
        val audio = ModelInfo.parse("""{"id":"music","architecture":{"input_modalities":["text"],"output_modalities":["audio"]}}""")
        assertThrows(ApiFailure::class.java) {
            buildChatBody(Dialect.OPENROUTER, ChatRequest("music", messages(), info = audio))
        }
    }
    private val claude =
        ModelInfo.parse(
            """{"id":"anthropic/claude","name":"Claude","context_length":200000,"architecture":{"input_modalities":["text","image"],"output_modalities":["text"]},
               "supported_parameters":["tools","reasoning","temperature","top_p","max_tokens","stop","structured_outputs"],"reasoning":{"supported_efforts":["high","medium","low"],"mandatory":false},
               "pricing":{"prompt":"0.000003","completion":"0.000015"}}"""
        )

    private fun messages(text: String = "hi") = turnsJson(listOf(Turn("system", "sys"), Turn("user", text)), false)

    @Test
    fun openRouterBodyUsesReasoningObjectWebPluginAndOnlySupportedParams() {
        val body =
            buildChatBody(
                Dialect.OPENROUTER,
                ChatRequest("anthropic/claude", messages(), options = GenerationOptions(temperature = 0.4, seed = 7, reasoningEffort = "high", webSearch = true, webMaxResults = 3), info = claude),
            )
        assertEquals("high", body.getJSONObject("reasoning").getString("effort"))
        assertEquals("web", body.getJSONArray("plugins").getJSONObject(0).getString("id"))
        assertEquals(3, body.getJSONArray("plugins").getJSONObject(0).getInt("max_results"))
        assertEquals(0.4, body.getDouble("temperature"), 0.0)
        assertFalse("seed is not supported by this model", body.has("seed"))
        assertTrue(body.getJSONObject("stream_options").getBoolean("include_usage"))
    }

    /**
     * character_lifelike.md § 9 (the user, 2026-10-17): Claude caches a prompt only up to a block marked `cache_control`. The
     * fixed system text — the leading, unchanging part (rc.11) — is marked; the turn's own system text and the dialogue are
     * not, and other models get the body as before.
     */
    @Test
    fun claudeMarksTheFixedPrefixForThePromptCache() {
        val turns = turnsJson(listOf(Turn("system", "FIXED"), Turn("user", "q1"), Turn("assistant", "a1"), Turn("system", "STATE"), Turn("user", "q2")), false)
        val direct = buildChatBody(Dialect.ANTHROPIC, ChatRequest("claude", turnsJson(listOf(Turn("system", "FIXED"), Turn("system", "STATE"), Turn("user", "q")), true)))
        val blocks = direct.getJSONArray("system")
        assertEquals("ephemeral", blocks.getJSONObject(0).getJSONObject("cache_control").getString("type"))
        assertFalse("the turn's own text is not in the cached prefix", blocks.getJSONObject(1).has("cache_control"))
        val routed = buildChatBody(Dialect.OPENROUTER, ChatRequest("anthropic/claude-opus-5.5", turns)).getJSONArray("messages")
        val first = routed.getJSONObject(0).getJSONArray("content").getJSONObject(0)
        assertEquals("FIXED", first.getString("text"))
        assertEquals("ephemeral", first.getJSONObject("cache_control").getString("type"))
        assertEquals("only the first system message is marked", "STATE", routed.getJSONObject(3).getString("content"))
        assertEquals("q2", routed.getJSONObject(4).getString("content"))
        assertEquals("the request's own copy is unchanged", "FIXED", turns.getJSONObject(0).getString("content"))
        val other = buildChatBody(Dialect.OPENROUTER, ChatRequest("deepseek/deepseek-v4.1-flash", turns)).getJSONArray("messages")
        assertEquals("a model that caches by itself gets the body as before", "FIXED", other.getJSONObject(0).getString("content"))
    }

    @Test
    fun anthropicBodyMovesSystemAndSetsThinkingBudget() {
        val body =
            buildChatBody(
                Dialect.ANTHROPIC,
                ChatRequest("claude", turnsJson(listOf(Turn("system", "rules"), Turn("user", "q")), true), options = GenerationOptions(temperature = 0.5, maxTokens = 1000, reasoningEffort = "medium", webSearch = true)),
            )
        assertEquals("rules", systemText(body))
        assertEquals(1, body.getJSONArray("messages").length())
        assertEquals(8192, body.getJSONObject("thinking").getInt("budget_tokens"))
        assertTrue("max_tokens must exceed thinking budget", body.getInt("max_tokens") > 8192)
        assertFalse("temperature is not allowed with thinking", body.has("temperature"))
        assertEquals("web_search_20250305", body.getJSONArray("tools").getJSONObject(0).getString("type"))
    }

    @Test
    fun rawParametersMergeAfterTypedAndCannotOverrideMessages() {
        val body = buildChatBody(Dialect.OPENAI_COMPATIBLE, ChatRequest("m", messages(), options = GenerationOptions(temperature = 0.2), rawParameters = """{"temperature":0.9,"provider":{"order":["x"]}}"""))
        assertEquals(0.9, body.getDouble("temperature"), 0.0)
        assertEquals("x", body.getJSONObject("provider").getJSONArray("order").getString(0))
        assertThrows(IllegalArgumentException::class.java) { buildChatBody(Dialect.OPENAI_COMPATIBLE, ChatRequest("m", messages(), rawParameters = """{"messages":[]}""")) }
    }

    @Test
    fun userTextIsSentVerbatim() {
        val text = "  <b>exact</b>\n\t«текст» \u0000? "
        val body = buildChatBody(Dialect.OPENROUTER, ChatRequest("m", messages(text)))
        assertEquals(text, body.getJSONArray("messages").getJSONObject(1).getString("content"))
    }

    @Test
    fun openRouterWebAsToolOffersTheServerToolInsteadOfThePlugin() {
        val tool = ToolSpec("calculator", "calc", JSONObject().put("type", "object"))
        val body = buildChatBody(
            Dialect.OPENROUTER,
            ChatRequest("anthropic/claude", messages(), tools = listOf(tool), options = GenerationOptions(webSearch = true, webMaxResults = 4, webAsTool = true), info = claude),
        )
        assertFalse("no search on every request", body.has("plugins"))
        val tools = body.getJSONArray("tools")
        assertEquals("calculator", tools.getJSONObject(0).getJSONObject("function").getString("name"))
        assertEquals(WEB_SERVER_TOOL, tools.getJSONObject(1).getString("type"))
        assertEquals(4, tools.getJSONObject(1).getJSONObject("parameters").getInt("max_results"))
        val alone = buildChatBody(Dialect.OPENROUTER, ChatRequest("anthropic/claude", messages(), options = GenerationOptions(webSearch = true, webAsTool = true), info = claude))
        assertEquals(WEB_SERVER_TOOL, alone.getJSONArray("tools").getJSONObject(0).getString("type"))
    }

    /**
     * WEB-02 (the user's screenshot, Pixel 10 8.2.4, Character 1 on gemini-4-argon): Gemini rejects a built-in web tool sent next to
     * function declarations with HTTP 400 unless `tool_config.include_server_side_tool_invocations` is set. FlaK sets it only for
     * Google models when both the web tool and function tools are present; other providers never get it.
     */
    @Test
    fun geminiGetsServerSideToolInvocationsWhenWebAndFunctionToolsAreBothSent() {
        val tool = ToolSpec("generate_character_image", "photo", JSONObject().put("type", "object"))
        val gemini = buildChatBody(
            Dialect.OPENROUTER,
            ChatRequest("google/gemini-4-argon", messages(), tools = listOf(tool), options = GenerationOptions(webSearch = true, webAsTool = true), info = claude),
        )
        assertTrue("the flag is set for Gemini with both tool kinds", gemini.getJSONObject("tool_config").getBoolean("include_server_side_tool_invocations"))
        // Web tool but no function tools: no conflict, no flag.
        val geminiWebOnly = buildChatBody(Dialect.OPENROUTER, ChatRequest("google/gemini-4-argon", messages(), options = GenerationOptions(webSearch = true, webAsTool = true), info = claude))
        assertFalse("web alone needs no flag", geminiWebOnly.has("tool_config"))
        // The web plugin path (main/project chat, webAsTool off) needs the flag on Gemini too: OpenRouter turns the plugin into
        // Gemini's built-in search, which conflicts with the function tools (the user's live main-chat test, 8.2.5).
        val geminiPlugin = buildChatBody(
            Dialect.OPENROUTER,
            ChatRequest("google/gemini-4-argon", messages(), tools = listOf(tool), options = GenerationOptions(webSearch = true), info = claude),
        )
        assertTrue("the plugin path also gets the flag on Gemini", geminiPlugin.getJSONObject("tool_config").getBoolean("include_server_side_tool_invocations"))
        assertTrue("the web plugin is still sent", geminiPlugin.has("plugins"))
        // Another provider with the same combination is untouched.
        val other = buildChatBody(
            Dialect.OPENROUTER,
            ChatRequest("anthropic/claude", messages(), tools = listOf(tool), options = GenerationOptions(webSearch = true, webAsTool = true), info = claude),
        )
        assertFalse("only Google gets the flag", other.has("tool_config"))
        // Google with tools but no web: no built-in tool, no flag.
        val geminiNoWeb = buildChatBody(Dialect.OPENROUTER, ChatRequest("google/gemini-4-argon", messages(), tools = listOf(tool), options = GenerationOptions()))
        assertFalse("no web, no flag", geminiNoWeb.has("tool_config"))
    }

    @Test
    fun openRouterWebPluginCarriesACustomSearchPrompt() {
        val body = buildChatBody(Dialect.OPENROUTER, ChatRequest("anthropic/claude", messages(), options = GenerationOptions(webSearch = true, webPrompt = "optional reference"), info = claude))
        assertEquals("optional reference", body.getJSONArray("plugins").getJSONObject(0).getString("search_prompt"))
        val plain = buildChatBody(Dialect.OPENROUTER, ChatRequest("anthropic/claude", messages(), options = GenerationOptions(webSearch = true), info = claude))
        assertFalse(plain.getJSONArray("plugins").getJSONObject(0).has("search_prompt"))
    }

    @Test
    fun aServerToolCallIsNeverHandedToFlaKToExecute() {
        val p = StreamParser(Dialect.OPENROUTER)
        val events = mutableListOf<StreamEvent>()
        listOf(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"s1","function":{"name":"openrouter:web_search","arguments":"{\"query\":\"london\"}"}}]}}]}""",
            """{"choices":[{"delta":{"content":"Answer"}}]}""",
            """{"choices":[{"delta":{},"finish_reason":"stop"}]}""",
            "[DONE]",
        ).forEach { events += p.accept(it) }
        events += p.finish()
        assertTrue(events.none { it is StreamEvent.Tool })
        assertEquals("Answer", events.filterIsInstance<StreamEvent.Text>().joinToString("") { it.value })
    }

    /** NET-09 (audit 9.5.0): two calls sent at «index: 0» with their own ids stay two; a bare delta continues the latest call. */
    @Test
    fun parallelToolCallsWithOneIndexStayApart() {
        val p = StreamParser(Dialect.OPENROUTER)
        val events = mutableListOf<StreamEvent>()
        listOf(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_a","function":{"name":"web_search","arguments":"{\"query\":\"a\"}"}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_b","function":{"name":"calculator","arguments":"{\"expr"}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"function":{"arguments":"ession\":\"2+2\"}"}}]}}]}""",
            """{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""",
            "[DONE]",
        ).forEach { events += p.accept(it) }
        events += p.finish()
        val calls = events.filterIsInstance<StreamEvent.Tool>().map { it.call }
        assertEquals(listOf("web_search", "calculator"), calls.map { it.name })
        assertEquals("{\"query\":\"a\"}", calls[0].arguments)
        assertEquals("{\"expression\":\"2+2\"}", calls[1].arguments)
    }

    @Test
    fun openAiStreamParsesTextReasoningCitationsToolCallsAndFinish() {
        val p = StreamParser(Dialect.OPENROUTER)
        val events = mutableListOf<StreamEvent>()
        listOf(
                """{"choices":[{"delta":{"reasoning":"secret thoughts"}}]}""",
                """{"choices":[{"delta":{"content":"Hello"}}]}""",
                """{"choices":[{"delta":{"annotations":[{"type":"url_citation","url_citation":{"url":"https://a.example/x","title":"A","content":"snip"}}]}}]}""",
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","function":{"name":"calculator","arguments":"{\"expr"}}]}}]}""",
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"ession\":\"2+2\"}"}}]}}]}""",
                """{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""",
                """{"choices":[{"delta":{},"finish_reason":"tool_calls"}],"usage":{"total_tokens":10}}""",
                "[DONE]",
            )
            .forEach { events += p.accept(it) }
        events += p.finish()
        assertTrue(p.finished)
        val reasoning = events.filterIsInstance<StreamEvent.Reasoning>().single()
        assertEquals("only the size of private reasoning is exposed", 15, reasoning.characters)
        assertFalse(events.any { it is StreamEvent.Text && it.value.contains("secret") })
        assertEquals("Hello", events.filterIsInstance<StreamEvent.Text>().joinToString("") { it.value })
        assertEquals("https://a.example/x", events.filterIsInstance<StreamEvent.Cite>().single().citation.url)
        val call = events.filterIsInstance<StreamEvent.Tool>().single().call
        assertEquals("calculator", call.name)
        assertEquals("2+2", JSONObject(call.arguments).getString("expression"))
        assertEquals(1, events.filterIsInstance<StreamEvent.Finish>().size)
        assertEquals(StreamEvent.Done, events.last())
    }

    @Test
    fun anthropicNonStreamingMessageReturnsVisibleTextAndTerminalState() {
        val p = StreamParser(Dialect.ANTHROPIC)
        val events = p.accept("""{"type":"message","content":[{"type":"thinking","thinking":"private"},{"type":"text","text":"{\"action\":\"TEXT_RESPONSE\"}"}],"stop_reason":"end_turn","usage":{"input_tokens":4,"output_tokens":3}}""") + p.finish()
        assertEquals("{\"action\":\"TEXT_RESPONSE\"}", events.filterIsInstance<StreamEvent.Text>().joinToString("") { it.value })
        assertTrue(events.any { it is StreamEvent.Finish })
        assertFalse(events.filterIsInstance<StreamEvent.Text>().any { it.value.contains("private") })
        assertTrue(p.finished)
        // Z2-02: the thinking block is kept for the next tool step, as with streaming.
        assertEquals("thinking", events.filterIsInstance<StreamEvent.Opaque>().single().block.getString("type"))
    }

    /** Z2-04: OpenAI's o-series and gpt-5 get max_completion_tokens from the direct API, which publishes no parameter list. */
    @Test
    fun openAiReasoningModelsGetMaxCompletionTokens() {
        val turns = turnsJson(listOf(Turn("user", "q")), false)
        val o3 = buildChatBody(Dialect.OPENAI_COMPATIBLE, ChatRequest("o3-mini", turns, options = GenerationOptions(maxTokens = 500)))
        assertEquals(500, o3.getInt("max_completion_tokens")); assertFalse(o3.has("max_tokens"))
        val gpt5 = buildChatBody(Dialect.OPENAI_COMPATIBLE, ChatRequest("gpt-5-mini", turns, options = GenerationOptions(maxTokens = 500)))
        assertTrue(gpt5.has("max_completion_tokens"))
        val other = buildChatBody(Dialect.OPENAI_COMPATIBLE, ChatRequest("llama-3", turns, options = GenerationOptions(maxTokens = 500)))
        assertEquals(500, other.getInt("max_tokens"))
    }

    @Test
    fun anthropicStreamKeepsSignedThinkingForToolLoopButNotAsText() {
        val p = StreamParser(Dialect.ANTHROPIC)
        val events = mutableListOf<StreamEvent>()
        listOf(
                """{"type":"message_start","message":{"usage":{"input_tokens":5}}}""",
                """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""",
                """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"hmm"}}""",
                """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"sig"}}""",
                """{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}""",
                """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"Answer"}}""",
                """{"type":"content_block_delta","index":1,"delta":{"type":"citations_delta","citation":{"url":"https://b.example","title":"B","cited_text":"t"}}}""",
                """{"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"tu_1","name":"web_search"}}""",
                """{"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{\"query\":\"x\"}"}}""",
                """{"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":9}}""",
                """{"type":"message_stop"}""",
            )
            .forEach { events += p.accept(it) }
        events += p.finish()
        assertEquals("Answer", events.filterIsInstance<StreamEvent.Text>().joinToString("") { it.value })
        val opaque = events.filterIsInstance<StreamEvent.Opaque>().single().block
        assertEquals("thinking", opaque.getString("type"))
        assertEquals("sig", opaque.getString("signature"))
        val turn = assistantToolTurn(Dialect.ANTHROPIC, "Answer", events.filterIsInstance<StreamEvent.Tool>().map { it.call }, listOf(opaque))
        val content = turn.getJSONArray("content")
        assertEquals("thinking", content.getJSONObject(0).getString("type"))
        assertEquals("tool_use", content.getJSONObject(2).getString("type"))
        assertEquals("x", content.getJSONObject(2).getJSONObject("input").getString("query"))
    }

    @Test
    fun streamErrorEventBecomesNormalizedFailure() {
        val e = assertThrows(ApiFailure::class.java) { StreamParser(Dialect.OPENROUTER).accept("""{"error":{"code":429,"message":"slow down"}}""") }
        assertEquals(ErrorKind.RateLimited, e.errorKind)
        assertEquals("slow down", e.normalized().message)
    }

    @Test
    fun anEmptyKeepAliveAndANullErrorFieldDoNotFailTheTurn() {
        val parser = StreamParser(Dialect.OPENROUTER)
        assertTrue(parser.accept("").isEmpty())
        val events = parser.accept("""{"error":null,"choices":[{"index":0,"delta":{"content":"Привіт"}}]}""")
        assertEquals(listOf("Привіт"), events.filterIsInstance<StreamEvent.Text>().map { it.value })
        // A real error object still fails the turn.
        assertThrows(ApiFailure::class.java) { parser.accept("""{"error":{"code":502,"message":"upstream"}}""") }
        assertThrows("malformed data is still a failure", org.json.JSONException::class.java) { parser.accept("not json") }
    }

    @Test
    fun normalizedErrorsCoverTransportFailures() {
        assertEquals(ErrorKind.Timeout, java.net.SocketTimeoutException("t").normalized().kind)
        assertEquals(ErrorKind.NetworkError, java.net.UnknownHostException("h").normalized().kind)
        assertEquals(ErrorKind.ContextLengthExceeded, ErrorKind.of(errorKind(400, "maximum context length exceeded")))
        assertEquals(ErrorKind.UnsupportedFeature, ErrorKind.of(errorKind(404, "")))
        // NET-03 (audit 9.5.0): a rate limit, a balance and a context overflow that name tokens are what they are, not «prompt too long».
        assertEquals(ErrorKind.RateLimited, ErrorKind.of(errorKind(429, "This request would exceed your organization's rate limit of 30,000 input tokens per minute")))
        assertNotEquals(ErrorKind.PromptTooLong, ErrorKind.of(errorKind(402, "Prompt tokens limit exceeded: 12000 > 8000")))
        assertEquals(ErrorKind.ContextLengthExceeded, ErrorKind.of(errorKind(400, "This model's maximum context length is 128000 tokens. However, your text input is too long")))
        val roundTrip = NormalizedError.from(NormalizedError(ErrorKind.Unauthorized, "bad key", "P", "e", 401, "r").toJson())!!
        assertEquals(401, roundTrip.status)
        assertEquals("bad key", roundTrip.message)
    }

    @Test
    fun modelInfoReadsOpenRouterMetadata() {
        assertTrue(claude.capabilities.vision && claude.capabilities.tools && claude.capabilities.structuredOutput)
        assertEquals(listOf("high", "medium", "low"), claude.reasoning.efforts)
        assertEquals(3.0, claude.pricing.perMillion(claude.pricing.prompt)!!, 1e-9)
        val image =
            ModelInfo.parse(
                """{"id":"img","_api":"images","supported_parameters":{"aspect_ratio":{"type":"enum","values":["1:1","16:9"]},"n":{"type":"range","min":1,"max":4},"seed":{"type":"boolean"}}}"""
            )
        assertEquals(ModelApi.IMAGES, image.api)
        assertEquals(listOf("1:1", "16:9"), (image.param("aspect_ratio") as ParamSpec.Choice).values)
        assertTrue((image.param("n") as ParamSpec.Range).integer)
        assertTrue(image.param("seed") is ParamSpec.Toggle)
        val chatImage = ModelInfo.parse("""{"id":"g","architecture":{"modality":"text+image->text+image"}}""")
        assertTrue(chatImage.capabilities.images && chatImage.capabilities.vision)
        assertEquals(ModelApi.CHAT, chatImage.api)
    }

    @Test
    fun calculatorEvaluatesExpressions() {
        assertEquals(14.0, Calculator.evaluate("2 + 3 * 4"), 0.0)
        assertEquals(20.0, Calculator.evaluate("(2+3)*4"), 0.0)
        assertEquals(512.0, Calculator.evaluate("2^3^2"), 0.0)
        assertEquals(-1.5, Calculator.evaluate("-3/2"), 0.0)
        assertThrows(IllegalArgumentException::class.java) { Calculator.evaluate("1/0") }
    }

    @Test
    fun chunkerOverlapsAndVectorsRoundTrip() {
        val text = (1..400).joinToString(" ") { "слово$it." }
        val chunks = Chunker(size = 600, overlap = 100).chunks(text)
        assertTrue(chunks.size > 3)
        assertTrue(chunks.all { it.length <= 600 })
        assertTrue("chunks overlap", chunks[1].startsWith(chunks[0].takeLast(60).substringAfter(' ').take(10)) || chunks[0].takeLast(100).contains(chunks[1].take(8)))
        val v = floatArrayOf(0.1f, -2f, 3.5f)
        assertArrayEquals(v, decodeVector(encodeVector(v)), 0f)
        assertEquals(1f, cosine(v, v), 1e-6f)
    }

    @Test
    fun markdownSegmentsSplitCodeIncludingUnclosedStreamingFence() {
        val parts = segments("Intro\n```kotlin\nval x = 1\n```\nMiddle\n```py\nprint(1)")
        assertEquals(4, parts.size)
        assertEquals("kotlin", (parts[1] as Segment.Code).language)
        assertTrue((parts[1] as Segment.Code).closed)
        assertFalse((parts[3] as Segment.Code).closed)
        assertEquals("print(1)", (parts[3] as Segment.Code).code)
    }

    @Test
    fun proseBlocksKeepMathAndListsTogetherSoStreamingReparsesOnlyTheTail() {
        val text = "Para one.\n\nPara two\ncontinues.\n\n\$\$\na = b\n\nc = d\n\$\$\n\n1. first\n\n2. second\n\nEnd \$\$x\$\$ inline."
        val blocks = proseBlocks(text)
        assertEquals(listOf("Para one.", "Para two\ncontinues.", "\$\$\na = b\n\nc = d\n\$\$", "1. first\n\n2. second", "End \$\$x\$\$ inline."), blocks)
        // Appending streamed text changes only the last block.
        val more = proseBlocks("$text more words")
        assertEquals(blocks.dropLast(1), more.dropLast(1))
    }

    /**
     * BUG2 (device report): character-chat streaming looked visually jerky. Root cause:
     * `MarkdownText`'s `LaunchedEffect` re-parsed the whole accumulated Markdown from scratch on
     * every streaming tick (every ~50 ms), synchronously on the main thread whenever the text was
     * still under 1500 chars — true for most of a reply, and the cost grows with the string. The
     * synchronous fast path must stay for a message's very first frame only (no scrollback
     * pop-in); every later re-parse triggered by streaming must move off the main thread.
     */
    @Test
    fun streamingReparsesAfterTheFirstFrameNeverBlockTheMainThread() {
        val src = java.io.File("src/main/java/dev/flak/ai/ui/chat/Markdown.kt").readText()
        val effect = src.substringAfter("LaunchedEffect(markdown, renderer) {").substringBefore("\n    }")
        assertFalse(
            "a length-gated synchronous parse inside LaunchedEffect reintroduces the streaming jank (BUG2)",
            effect.contains("markdown.length"),
        )
        assertTrue(
            "LaunchedEffect must always defer parsing off the main thread except on a cache hit",
            effect.contains("withContext(Dispatchers.Default)"),
        )
    }

    @Test
    fun citationsLinkOnlyKnownNumbers() {
        assertEquals("a [[1]](flak-source:1) b [7] c [2](http://x)", linkCitations("a [1] b [7] c [2](http://x)", 2))
    }

    @Test
    fun toolResultsUseDialectShapes() {
        val call = ToolCall("id1", "calc", "{}")
        val openai = toolResultTurns(Dialect.OPENROUTER, listOf(call to "4"))
        assertEquals("tool", openai.single().getString("role"))
        val anthropic = toolResultTurns(Dialect.ANTHROPIC, listOf(call to "4"))
        assertEquals("tool_result", anthropic.single().getJSONArray("content").getJSONObject(0).getString("type"))
    }

    /** Prompt-cache layout: the per-turn system text stays in place only where a later system message is accepted. */
    @Test fun perTurnContextStaysBeforeTheLatestMessageExceptOnGenericServers() {
        val turns = listOf(Turn("system", "FIXED"), Turn("user", "u1"), Turn("assistant", "a1"), Turn("system", "STATE", perTurn = true), Turn("user", "u2"))
        assertEquals(turns, cacheLayout(turns, Dialect.OPENROUTER))
        assertEquals(turns, cacheLayout(turns, Dialect.ANTHROPIC))
        val generic = cacheLayout(turns, Dialect.OPENAI_COMPATIBLE)
        assertEquals(listOf("system", "user", "assistant", "user"), generic.map { it.role })
        assertEquals("FIXED\n\nSTATE", generic.first().text)
        // Anthropic joins every system text into its `system` field: fixed first, then this turn's.
        val anthropic = buildChatBody(Dialect.ANTHROPIC, ChatRequest("claude", turnsJson(turns, true)))
        assertEquals("FIXED\n\nSTATE", systemText(anthropic))
        assertEquals(3, anthropic.getJSONArray("messages").length())
    }

    /** A model that cannot call tools: the paid lookup classification only for a turn that could be a lookup. */
    @Test fun shortStatementsNeverBuyALookupClassification() {
        for (t in listOf("Сумую", "Я вдома", "Добраніч, коханий", "Обіймаю тебе міцно")) assertFalse(t, WebAccess.mayAskForWeb(t))
        for (t in listOf("Яка зараз погода?", "знайди рецепт борщу", "а що там у них з новим альбомом, вийшов уже чи ні", "Котра година в Токіо?", "Розкажи про новий фільм Нолана", "tell me about Lviv", "Хто такий Сковорода")) assertTrue(t, WebAccess.mayAskForWeb(t))
    }
}
