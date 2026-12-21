package com.prism.music.data.stream

import com.prism.music.core.CoreLog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.add
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * Solves the challenges in signed-in stream URLs (the "s" signature and the "n" throttling parameter)
 * with YouTube's own player JS. NewPipe's regexes no longer find those functions, so this runs yt-dlp's
 * EJS solver (assets/ejs, Unlicense), which finds them in the player's syntax tree, in [engine]: WebView's V8
 * through Jetpack's JavaScriptEngine on the phone (`AndroidJsEngine` in :app), V8 on the desktop. Blocking: never call
 * it on a UI thread.
 */
class PlayerJsSolver(private val http: OkHttpClient, private val engine: JsEngine) {
    /** [variant]: which of [VARIANTS] the code is. */
    private class Player(val id: String, val code: String, val sts: Int, val variant: Int = 0)

    private val lock = Any()
    /** The latest player and the one before it, so songs resolved just before a player change still decipher. */
    private val players = LinkedHashMap<String, Player>()
    private var latestId: String? = null
    private var checkedAt = 0L
    /** The context EJS and the player's solvers are loaded in. */
    private var context: JsContext? = null
    /** The player whose solvers the context holds. */
    private var loadedId: String? = null

    /** The current player's id and signature timestamp; player requests send the timestamp so their ciphers match it. */
    fun currentPlayer(): Pair<String, Int> = synchronized(lock) { latest().let { it.id to it.sts } }

    /** Solves [sig] and [n] (either may be null) with player [playerId]'s functions. */
    fun solve(playerId: String, sig: String?, n: String?): Pair<String?, String?> = synchronized(lock) {
        engine.checkThread()
        val cx = contextFor(playerId)
        val args = buildJsonArray { add(sig); add(n) }.toString()
        val out = Json.parseToJsonElement(evaluate(cx, "prismSolve.apply(null, $args)", SOLVE_TIMEOUT_S)) as JsonObject
        out["error"]?.jsonPrimitive?.contentOrNull?.let { throw IOException("Player JS: $it") }
        out["sig"]?.jsonPrimitive?.contentOrNull to out["n"]?.jsonPrimitive?.contentOrNull
    }

    private fun latest(): Player {
        val now = System.currentTimeMillis()
        val known = latestId?.let { players[it] }
        if (known != null && now - checkedAt < RECHECK_MS) return known
        val id = try {
            PLAYER_ID.find(get("https://www.youtube.com/iframe_api"))?.groupValues?.get(1) ?: throw IOException("No player id in iframe_api")
        } catch (e: IOException) {
            return known ?: throw e
        }
        checkedAt = now
        latestId = id
        return player(id)
    }

    private fun player(id: String, from: Int = 0): Player {
        players[id]?.let { if (it.variant >= from) return it }
        var last: IOException? = null
        for (v in from until VARIANTS.size) {
            val p = try {
                val code = get(playerUrl(id, VARIANTS[v]))
                val sts = STS.find(code)?.groupValues?.get(1)?.toInt() ?: throw IOException("No signature timestamp in player $id (${VARIANTS[v]})")
                Player(id, code, sts, v)
            } catch (e: IOException) { last = e; continue }
            players[id] = p
            while (players.size > 2) players.remove(players.keys.first { it != id })
            return p
        }
        throw last ?: IOException("No player $id")
    }

    private fun get(url: String): String {
        val req = Request.Builder().url(url).header("User-Agent", DESKTOP_UA).build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code} for $url")
            return r.body.string()
        }
    }

    private fun contextFor(playerId: String): JsContext {
        context?.let { if (loadedId == playerId) return it }
        var p = player(playerId)
        while (true) {
            val cx = context ?: newContext()
            val result = evaluate(cx, "prismLoad(${JsonPrimitive(p.code)})", LOAD_TIMEOUT_S, large = true)
            if (result == "ok") {
                loadedId = playerId
                return cx
            }
            // This copy of the player doesn't load in EJS: the next variant, if there is one (yt-dlp #18123).
            if (p.variant + 1 >= VARIANTS.size) throw IOException("Player JS $playerId: $result")
            CoreLog.w("PlayerJsSolver", "Player $playerId (${VARIANTS[p.variant]}) didn't load: ${result.take(120)}; trying ${VARIANTS[p.variant + 1]}")
            p = player(playerId, p.variant + 1)
        }
    }

    /**
     * A context with EJS loaded. It becomes [context] only once EJS has loaded: one that failed half way (EJS threw, or
     * the engine gave up) is closed here, so the next solve opens a fresh one rather than calling a context without
     * `prismLoad` in it.
     */
    private fun newContext(): JsContext {
        val lib = engine.ejs("yt.solver.lib.min.js")
        val core = engine.ejs("yt.solver.core.min.js")
        val cx = engine.open()
        try {
            evaluate(cx, "$LOCALE_GUARD\n$lib\nvar meriyah = lib.meriyah, astring = lib.astring;\n$core\n$GLUE", LOAD_TIMEOUT_S)
        } catch (e: Throwable) {
            runCatching { cx.close() }
            throw e
        }
        context = cx
        loadedId = null
        return cx
    }

    /**
     * Evaluates [script] in [cx]. A script that threw ([JsScriptException]) leaves the context as it was; any other failure
     * means the context is gone or stuck, so it's dropped (the next solve opens a fresh one).
     */
    private fun evaluate(cx: JsContext, script: String, timeoutS: Long, large: Boolean = false): String = try {
        cx.evaluate(script, timeoutS, large)
    } catch (e: JsScriptException) {
        throw e
    } catch (e: StreamException) {
        // The device can't run it at all ("Update Android System WebView"): said as it is, and the context let go.
        reset()
        throw e
    } catch (e: Exception) {
        reset()
        throw e as? IOException ?: IOException("Player JS failed: $e", e)
    }

    /** Lets the sandbox go (the self-test's own solver, once it has solved its one signature). */
    fun close() = synchronized(lock) { reset() }

    private fun reset() {
        runCatching { context?.close() }
        context = null
        loadedId = null
    }

    companion object {
        private val PLAYER_ID = Regex("""player\\?/([0-9a-fA-F]{8})\\?/""")
        private val STS = Regex("""(?:signatureTimestamp|sts)\s*:\s*(\d{5})""")

        /**
         * The copies of a player Prism asks for, in order. Since 23 November 2026 the desktop copy (`player_ias`) of
         * players 05a4ffc0, b485e332, b17b74e6 and 92eef845 stops EJS ("a.addOnDisposeCallback is not a function"), so
         * no signed-in link could be unlocked: Premium's 256 kbps fell back to the usual stream, and songs only the
         * account may play failed. yt-dlp 2026.11.23 asks for the TV copy instead (yt-dlp #18123, #18124); the
         * desktop copy stays as the fallback.
         */
        internal val VARIANTS = listOf("tv-player-ias.vflset/tv-player-ias.js", "player_ias.vflset/en_US/base.js")

        internal fun playerUrl(id: String, variant: String) = "https://www.youtube.com/s/player/$id/$variant"
        private const val RECHECK_MS = 60 * 60_000L
        private const val LOAD_TIMEOUT_S = 60L
        private const val SOLVE_TIMEOUT_S = 15L

        /**
         * The sandbox's V8 can come without locale data, and then every locale call throws "Internal error. Icu
         * error." YouTube's player 6b2fce74 calls `Number.toLocaleString` while it loads, so no ciphered link could
         * be solved: Premium quality and every song only the account may play failed (GitHub #179). Each locale call
         * falls back to its plain form when the real one throws; with locale data present nothing changes.
         */
        val LOCALE_GUARD = """
            (function () {
              function guard(proto, name, plain) {
                var real = proto && proto[name];
                if (typeof real !== "function") return;
                proto[name] = function () {
                  try { return real.apply(this, arguments); } catch (e) { return plain.apply(this, arguments); }
                };
              }
              guard(Number.prototype, "toLocaleString", function () { return String(Number(this)); });
              guard(typeof BigInt === "function" ? BigInt.prototype : null, "toLocaleString", function () { return String(this); });
              guard(Array.prototype, "toLocaleString", function () { return this.join(","); });
              guard(String.prototype, "toLocaleUpperCase", function () { return String(this).toUpperCase(); });
              guard(String.prototype, "toLocaleLowerCase", function () { return String(this).toLowerCase(); });
              guard(String.prototype, "localeCompare", function (other) {
                var a = String(this), b = String(other);
                return a < b ? -1 : a > b ? 1 : 0;
              });
              guard(String.prototype, "normalize", function () { return String(this); });
              guard(Date.prototype, "toLocaleString", function () { return this.toISOString(); });
              guard(Date.prototype, "toLocaleDateString", function () { return this.toISOString().slice(0, 10); });
              guard(Date.prototype, "toLocaleTimeString", function () { return this.toISOString().slice(11, 19); });
              if (typeof Intl === "object" && Intl) {
                ["NumberFormat", "DateTimeFormat", "Collator", "PluralRules", "RelativeTimeFormat", "ListFormat", "Segmenter"].forEach(function (k) {
                  var Real = Intl[k];
                  if (typeof Real !== "function") return;
                  try { new Real(); return; } catch (e) {}
                  Intl[k] = function () {
                    return {
                      format: function (v) { return String(v); },
                      formatToParts: function (v) { return [{ type: "literal", value: String(v) }]; },
                      compare: function (a, b) { a = String(a); b = String(b); return a < b ? -1 : a > b ? 1 : 0; },
                      select: function () { return "other"; },
                      segment: function (s) { return [{ segment: String(s), index: 0, input: String(s) }]; },
                      resolvedOptions: function () { return { locale: "en-US" }; },
                    };
                  };
                  Intl[k].supportedLocalesOf = function () { return ["en-US"]; };
                });
              }
            })();
        """.trimIndent()

        /**
         * prismLoad preprocesses a player with EJS and keeps its solvers (what EJS's getFromPrepared does
         * with a preprocessed player), so each solve is just two calls. Results are always strings.
         */
        private val GLUE = """
            var prismSolvers = null;
            function prismLoad(code) {
              try {
                var out = jsc({ type: "player", player: code, requests: [], output_preprocessed: true });
                if (out.type !== "result") return String(out.error).slice(0, 2000);
                var r = { n: null, sig: null };
                Function("_result", out.preprocessed_player)(r);
                if (!r.sig) return "no signature function found";
                prismSolvers = r;
                return "ok";
              } catch (e) {
                return String((e && e.stack) || e).slice(0, 2000);
              }
            }
            function prismSolve(sig, n) {
              try {
                return JSON.stringify({
                  sig: sig == null ? null : prismSolvers.sig(sig),
                  n: n == null || !prismSolvers.n ? n : prismSolvers.n(n),
                });
              } catch (e) {
                return JSON.stringify({ error: String(e).slice(0, 2000) });
              }
            }
            "ready";
        """.trimIndent()
    }
}
