package app.toque.core.recipes

import app.toque.core.companion.HttpHandler
import app.toque.core.companion.HttpLimits
import app.toque.core.companion.HttpRequest
import app.toque.core.companion.HttpResponse
import app.toque.core.companion.HttpServer
import app.toque.core.json.Json
import app.toque.core.json.list
import app.toque.core.json.obj
import app.toque.core.json.str
import app.toque.core.machine.Accessory
import java.security.MessageDigest

/**
 * Serveur web local pour l'éditeur de recettes et l'importateur Thermomix (URL, texte collé,
 * data.json). Repose sur [HttpServer] (aucune dépendance externe), sur le port [DEFAULT_PORT]
 * (8099, distinct du port 8088 de Toque Compagnon).
 */
interface WebEditorBridge {
    val accessCode: String
    fun listUserRecipes(): List<Recipe>
    fun getRecipe(id: String): Recipe?
    fun readImage(id: String): ByteArray? = null
    /** Enregistre la recette ; renvoie un éventuel avertissement (ex. photo distante ignorée). */
    fun saveRecipe(recipe: Recipe, imageUrl: String? = null, removeImage: Boolean = false): String?
    fun deleteRecipe(id: String)
    fun fetchUrl(url: String): String
    fun log(message: String)
}

class WebEditorServer(
    private val bridge: WebEditorBridge,
    val port: Int = DEFAULT_PORT,
) {
    private val server = HttpServer(
        handler = Handler(),
        port = port,
        limits = HttpLimits(maxBodyBytes = 4 * 1024 * 1024, maxConnections = 8, maxPerClient = 4),
        log = { bridge.log(it) },
    )

    val running: Boolean get() = server.running
    val boundPort: Int get() = server.boundPort

    fun start() = server.start()
    fun stop() = server.stop()

    private fun normalizeCode(s: String): String = s.uppercase().replace(Regex("[^A-Z0-9]"), "")

    private fun authorized(req: HttpRequest): Boolean {
        val expected = normalizeCode(bridge.accessCode)
        if (expected.isEmpty()) return false
        val got = normalizeCode(req.header("x-toque-code") ?: req.query["code"].orEmpty())
        if (got.length != expected.length) return false
        return MessageDigest.isEqual(got.toByteArray(Charsets.UTF_8), expected.toByteArray(Charsets.UTF_8))
    }

    private inner class Handler : HttpHandler {
        override fun maxBodyBytes(method: String, segments: List<String>, headers: Map<String, String>): Int =
            4 * 1024 * 1024

        override fun handle(request: HttpRequest): HttpResponse {
            val m = request.method
            val seg = request.segments
            if (m == "GET" && seg.isEmpty()) {
                return HttpResponse(200, "text/html; charset=utf-8", HTML.toByteArray(Charsets.UTF_8), SECURITY_HEADERS)
            }
            if (m == "GET" && seg == listOf("app.js")) {
                return HttpResponse(200, "application/javascript; charset=utf-8", APP_JS.toByteArray(Charsets.UTF_8), SECURITY_HEADERS)
            }
            if (seg.firstOrNull() != "api") return HttpResponse.text(404, "Not found")
            if (!authorized(request)) return HttpResponse.json(401, mapOf("error" to "Invalid access key"))

            return try {
                when {
                    m == "GET" && seg == listOf("api", "recipes") -> {
                        val list = bridge.listUserRecipes().map { r ->
                            linkedMapOf(
                                "id" to r.id,
                                "title" to r.title,
                                "servings" to r.servings,
                                "category" to r.category,
                                "steps" to r.steps.size,
                                "machineSteps" to r.machineSteps,
                                "hasImage" to r.image.isNotBlank(),
                                "tags" to r.tags,
                            )
                        }
                        HttpResponse.json(200, mapOf("recipes" to list))
                    }
                    m == "GET" && seg.size == 3 && seg[1] == "recipes" -> {
                        val id = seg[2]
                        if (!UserRecipes.isValidUserId(id)) return HttpResponse.json(400, mapOf("error" to "Invalid recipe ID"))
                        val r = bridge.getRecipe(id) ?: return HttpResponse.json(404, mapOf("error" to "Not found"))
                        HttpResponse.json(200, RecipeCodec.toMap(r))
                    }
                    m == "GET" && seg.size == 4 && seg[1] == "recipes" && seg[3] == "image" -> {
                        val id = seg[2]
                        if (!UserRecipes.isValidUserId(id)) return HttpResponse.json(400, mapOf("error" to "Invalid recipe ID"))
                        val bytes = bridge.readImage(id) ?: return HttpResponse.text(404, "No image")
                        HttpResponse(200, "image/jpeg", bytes, mapOf("X-Content-Type-Options" to "nosniff", "Cache-Control" to "no-store"))
                    }
                    m == "DELETE" && seg.size == 3 && seg[1] == "recipes" -> {
                        val id = seg[2]
                        if (!UserRecipes.isValidUserId(id)) return HttpResponse.json(400, mapOf("error" to "Not a valid user recipe ID"))
                        bridge.deleteRecipe(id)
                        HttpResponse.json(200, mapOf("ok" to true))
                    }
                    m == "POST" && seg == listOf("api", "parse-url") -> {
                        val body = Json.parse(request.bodyText).obj()
                        val url = body.str("url")?.trim().orEmpty()
                        if (!ThermomixImport.isAllowedPublicUrl(url))
                            return HttpResponse.json(400, mapOf("error" to "Only public http/https URLs are allowed"))
                        val html = bridge.fetchUrl(url)
                        val draft = ThermomixImport.fromHtml(html)
                            ?: return HttpResponse.json(422, mapOf("error" to "No structured schema.org Recipe found on that page — try Paste Recipe instead"))
                        HttpResponse.json(200, draftToMap(draft))
                    }
                    m == "POST" && seg == listOf("api", "parse-text") -> {
                        val body = Json.parse(request.bodyText).obj()
                        val text = body.str("text").orEmpty()
                        if (text.isBlank()) return HttpResponse.json(400, mapOf("error" to "Empty text"))
                        val draft = ThermomixImport.fromPastedText(text)
                        HttpResponse.json(200, draftToMap(draft))
                    }
                    m == "POST" && seg == listOf("api", "preview") -> {
                        val body = Json.parse(request.bodyText).obj()
                        val draft = parseDraft(body)
                        HttpResponse.json(200, draftToMap(draft))
                    }
                    m == "POST" && seg == listOf("api", "save") -> {
                        val body = Json.parse(request.bodyText).obj()
                        val title = body.str("title")?.trim().orEmpty()
                        if (title.isEmpty()) return HttpResponse.json(400, mapOf("error" to "Title is required"))
                        val rawId = body.str("id")?.trim().orEmpty()
                        val existing = if (rawId.isNotEmpty()) {
                            if (!UserRecipes.isValidUserId(rawId))
                                return HttpResponse.json(400, mapOf("error" to "Invalid recipe ID"))
                            bridge.getRecipe(rawId)
                                ?: return HttpResponse.json(404, mapOf("error" to "Recipe to update was not found"))
                        } else null
                        val removeImage = body["removeImage"] as? Boolean ?: false
                        val imageUrl = body.str("imageUrl")?.trim()?.takeIf { it.isNotEmpty() }
                        if (imageUrl != null && !ThermomixImport.isAllowedPublicUrl(imageUrl))
                            return HttpResponse.json(400, mapOf("error" to "Image URL must be a public http/https URL"))

                        val hasStructured = body["structuredSteps"] is List<*>
                        val recipe = if (hasStructured) {
                            val (built, errors) = buildStructuredRecipe(body, existing)
                            if (errors.isNotEmpty())
                                return HttpResponse.json(400, mapOf("error" to errors.joinToString("; "), "stepErrors" to errors))
                            built
                        } else {
                            val draft = parseDraft(body)
                            val converted = ThermomixImport.toUserRecipe(
                                draft = draft,
                                existingId = existing?.id,
                                imageName = if (removeImage) "" else existing?.image.orEmpty(),
                            )
                            if (existing != null) {
                                converted.copy(
                                    tags = (existing.tags + converted.tags).distinct(),
                                    notes = body.str("notes")?.trim() ?: converted.notes.ifEmpty { existing.notes },
                                )
                            } else converted
                        }
                        if (recipe.steps.isEmpty())
                            return HttpResponse.json(400, mapOf("error" to "At least one step is required"))
                        val warning = bridge.saveRecipe(recipe, imageUrl, removeImage)
                        val resp = linkedMapOf<String, Any?>(
                            "ok" to true,
                            "id" to recipe.id,
                            "title" to recipe.title,
                            "steps" to recipe.steps.size,
                            "machineSteps" to recipe.machineSteps,
                            "convertedSteps" to stepsPreview(recipe),
                        )
                        if (!warning.isNullOrBlank()) resp["warning"] = warning
                        HttpResponse.json(200, resp)
                    }
                    m == "POST" && seg == listOf("api", "import-json") -> {
                        val (recipes, bad) = ThermomixImport.parseDataJson(request.bodyText)
                        var created = 0
                        var updated = 0
                        for (r in recipes) {
                            if (bridge.getRecipe(r.id) != null) updated++ else created++
                            bridge.saveRecipe(r)
                        }
                        HttpResponse.json(200, mapOf("ok" to true, "imported" to recipes.size, "created" to created, "updated" to updated, "skipped" to bad))
                    }
                    else -> HttpResponse.json(404, mapOf("error" to "Unknown endpoint"))
                }
            } catch (e: Exception) {
                bridge.log("web-editor error: ${e.message}")
                HttpResponse.json(500, mapOf("error" to (e.message ?: e.javaClass.simpleName)))
            }
        }
    }

    private fun parseDraft(body: Map<String, Any?>) = ThermomixImport.Draft(
        title = body.str("title")?.trim().orEmpty(),
        servings = (body["servings"] as? Number)?.toInt()?.coerceIn(0, 99) ?: 0,
        prepMinutes = (body["prepMinutes"] as? Number)?.toInt()?.coerceAtLeast(0) ?: 0,
        totalMinutes = (body["totalMinutes"] as? Number)?.toInt()?.coerceAtLeast(0) ?: 0,
        category = body.str("category")?.trim().orEmpty(),
        author = body.str("author")?.trim().orEmpty(),
        imageUrl = body.str("imageUrl")?.trim().orEmpty(),
        ingredients = body["ingredients"].list().mapNotNull { it as? String },
        steps = body["steps"].list().mapNotNull { it as? String }.filter { it.isNotBlank() },
    )

    private fun buildStructuredRecipe(body: Map<String, Any?>, existing: Recipe?): Pair<Recipe, List<String>> {
        val errors = ArrayList<String>()
        val title = body.str("title")?.trim().orEmpty()
        val id = existing?.id ?: UserRecipes.newId(title)
        val ingredients = body["ingredients"].list().mapNotNull { item ->
            when (item) {
                is String -> item.trim().takeIf { it.isNotEmpty() }?.let { ThermomixImport.parseIngredient(it) }
                is Map<*, *> -> {
                    val o = item.obj()
                    val name = o.str("name")?.trim().orEmpty()
                    if (name.isEmpty()) null else Ingredient(o.str("qty")?.trim().orEmpty(), o.str("unit")?.trim().orEmpty(), name)
                }
                else -> null
            }
        }
        val steps = ArrayList<Step>()
        for ((idx, item) in body["structuredSteps"].list().withIndex()) {
            val o = item.obj()
            val text = o.str("text")?.trim().orEmpty()
            val mRaw = o["machine"] as? Map<*, *>
            val wRaw = o["weigh"] as? Map<*, *>
            var machine: StepMachine? = null
            if (mRaw != null) {
                val mo = mRaw.obj()
                val pStr = mo.str("program")?.trim()?.lowercase().orEmpty()
                if (pStr.isNotEmpty()) {
                    val prog = ThermomixImport.parseProgram(pStr)
                    if (prog == null) {
                        errors += "Step ${idx + 1}: unknown program '$pStr'"
                    } else {
                        val accStr = mo.str("accessory")?.trim()?.lowercase().orEmpty()
                        val acc = when (accStr) {
                            "", "blade" -> Accessory.BLADE
                            "whisk" -> Accessory.WHISK
                            else -> { errors += "Step ${idx + 1}: unknown accessory '$accStr'"; Accessory.BLADE }
                        }
                        val mc = StepMachine(
                            program = prog,
                            seconds = (mo["seconds"] as? Number)?.toInt() ?: 0,
                            speed = (mo["speed"] as? Number)?.toInt() ?: 0,
                            tempC = (mo["tempC"] as? Number)?.toInt() ?: 0,
                            reverse = mo["reverse"] as? Boolean ?: false,
                            accessory = acc,
                            pulses = (mo["pulses"] as? Number)?.toInt() ?: 0,
                        )
                        val bad = ThermomixImport.validateMachine(mc)
                        if (bad != null) errors += "Step ${idx + 1}: $bad"
                        else machine = mc
                    }
                }
            }
            var weigh: Weigh? = null
            if (wRaw != null) {
                val wo = wRaw.obj()
                val g = (wo["grams"] as? Number)?.toInt() ?: 0
                if (g > 0) {
                    if (g > 5000) errors += "Step ${idx + 1}: weigh grams out of range ($g g)"
                    else weigh = Weigh(wo.str("label")?.trim().orEmpty(), g)
                }
            }
            if (text.isEmpty() && machine == null && weigh == null) continue
            val prevStep = existing?.steps?.getOrNull(idx)
            val machineChanged = machine != null && machine != prevStep?.machine
            val clientReview = o["needsReview"] as? Boolean ?: false
            val clientAlone = o["reviewAlone"] as? Boolean ?: false
            val preserveReview = prevStep != null && machine == prevStep.machine
            val needsReview = if (machine == null) clientReview else (machineChanged || clientReview || (preserveReview && prevStep!!.needsReview))
            val reviewAlone = if (machine == null) false else (clientAlone || (preserveReview && prevStep!!.reviewAlone))
            steps += Step(text, machine, weigh, needsReview = needsReview, reviewAlone = reviewAlone)
        }
        val removeImage = body["removeImage"] as? Boolean ?: false
        val tags = body["tags"].list().mapNotNull { (it as? String)?.trim()?.takeIf { s -> s.isNotEmpty() } }
            .ifEmpty { existing?.tags ?: emptyList() }
        // Préserve les groupes d'ingrédients existants si la liste des ingrédients n'a pas changé.
        val existingFlat = existing?.ingredients?.flatMap { it.items }
        val finalIngredients = when {
            ingredients.isEmpty() -> emptyList()
            existing != null && existingFlat != null && existingFlat.map { listOf(it.qty, it.unit, it.name).filter(String::isNotEmpty).joinToString(" ") } ==
                ingredients.map { listOf(it.qty, it.unit, it.name).filter(String::isNotEmpty).joinToString(" ") } -> existing.ingredients
            else -> listOf(IngredientGroup("", ingredients))
        }
        val recipe = Recipe(
            id = id,
            title = title,
            category = body.str("category")?.trim().orEmpty(),
            tags = tags,
            servings = (body["servings"] as? Number)?.toInt()?.coerceIn(0, 99) ?: 0,
            prepMinutes = (body["prepMinutes"] as? Number)?.toInt()?.coerceAtLeast(0) ?: 0,
            totalMinutes = (body["totalMinutes"] as? Number)?.toInt()?.coerceAtLeast(0) ?: 0,
            ingredients = finalIngredients,
            steps = steps,
            source = RecipeSource.USER,
            image = if (removeImage) "" else existing?.image.orEmpty(),
            notes = body.str("notes")?.trim().orEmpty(),
            author = body.str("author")?.trim().orEmpty(),
        )
        return recipe to errors
    }

    private fun stepsPreview(r: Recipe): List<Map<String, Any?>> = r.steps.map { s ->
        linkedMapOf(
            "text" to s.text,
            "machine" to (s.machine?.summary ?: ""),
            "weigh" to (s.weigh?.let { "${it.grams} g ${it.label}".trim() } ?: ""),
            "review" to s.needsReview,
        )
    }

    private fun stripNobr(s: String): String = s.replace("<nobr>", "").replace("</nobr>", "")

    private fun draftToMap(d: ThermomixImport.Draft): Map<String, Any?> {
        val plainDraft = d.copy(steps = d.steps.map { stripNobr(it) })
        val preview = ThermomixImport.toUserRecipe(plainDraft)
        return linkedMapOf(
            "title" to plainDraft.title,
            "servings" to plainDraft.servings,
            "prepMinutes" to plainDraft.prepMinutes,
            "totalMinutes" to plainDraft.totalMinutes,
            "category" to plainDraft.category,
            "author" to plainDraft.author,
            "imageUrl" to plainDraft.imageUrl,
            "ingredients" to plainDraft.ingredients,
            "steps" to plainDraft.steps,
            "convertedSteps" to stepsPreview(preview),
        )
    }

    companion object {
        const val DEFAULT_PORT = 8099

        private val SECURITY_HEADERS = mapOf(
            "Content-Security-Policy" to "default-src 'none'; script-src 'self'; style-src 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; base-uri 'none'; form-action 'none'",
            "X-Content-Type-Options" to "nosniff",
            "Cache-Control" to "no-store",
        )

        private const val HTML = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Toque · Web Recipe Editor &amp; Thermomix Importer</title>
<style>
  :root{--bg:#0f172a;--card:#1e293b;--border:#334155;--text:#f1f5f9;--muted:#94a3b8;--accent:#38bdf8;--ok:#22c55e;--warn:#f59e0b;--bad:#ef4444}
  *{box-sizing:border-box} body{margin:0;font-family:system-ui,-apple-system,sans-serif;background:var(--bg);color:var(--text);padding:16px;max-width:920px;margin-inline:auto}
  h1{font-size:1.35rem;margin:0 0 12px} h2{margin:0 0 10px;font-size:1.1rem}
  .card{background:var(--card);border:1px solid var(--border);border-radius:14px;padding:16px;margin-bottom:14px}
  .tabs{display:flex;gap:8px;flex-wrap:wrap;margin-bottom:14px}
  button{background:var(--accent);color:#0f172a;border:0;border-radius:10px;padding:10px 14px;font-weight:600;cursor:pointer;font-size:.92rem}
  button.sec{background:#334155;color:var(--text)} button.del{background:var(--bad);color:#fff} button.tab.on{outline:2px solid #fff}
  input,textarea,select{width:100%;background:#0b1220;color:var(--text);border:1px solid var(--border);border-radius:10px;padding:9px;font:inherit;margin:5px 0 9px}
  textarea{min-height:120px;resize:vertical} label{font-size:.86rem;color:var(--muted);display:block}
  .row{display:flex;gap:10px;flex-wrap:wrap;align-items:center} .row>*{flex:1;min-width:110px}
  .msg{padding:10px 12px;border-radius:10px;margin:8px 0;font-size:.92rem} .ok{background:#14532d} .err{background:#7f1d1d}
  .step{background:#0b1220;border:1px solid var(--border);border-radius:10px;padding:10px;margin:6px 0}
  .chip{display:inline-block;padding:2px 8px;border-radius:999px;font-size:.8rem;margin:2px 6px 2px 0;background:#1e3a5f;color:#7dd3fc}
  .chip.w{background:#14532d;color:#86efac} .chip.r{background:#78350f;color:#fde68a}
  .item{display:flex;justify-content:space-between;align-items:center;gap:10px;padding:10px 0;border-bottom:1px solid var(--border)}
  .btns{display:flex;gap:8px;flex:0 0 auto}
  .thumb{max-width:180px;max-height:120px;border-radius:10px;border:1px solid var(--border);display:block;margin:6px 0}
  .hide{display:none}
</style>
</head>
<body>
<h1>Toque · Web Recipe Editor &amp; Thermomix Importer</h1>
<div id="auth" class="card">
  <label for="code">Access key (Robot Settings &rsaquo; Recipes &rsaquo; Web editor)</label>
  <div class="row"><input id="code" placeholder="XXXX-XXXX"><button id="btnLogin" type="button">Connect</button></div>
  <div id="authMsg"></div>
</div>
<div id="app" class="hide">
  <div class="tabs">
    <button class="tab on" data-tab="url" type="button">Import URL</button>
    <button class="tab sec" data-tab="paste" type="button">Paste Recipe</button>
    <button class="tab sec" data-tab="json" type="button">Import data.json</button>
    <button class="tab sec" data-tab="mine" type="button">My Recipes</button>
    <button class="sec" id="btnNew" type="button">+ New Recipe</button>
  </div>
  <div id="status"></div>
  <div id="p-url" class="card">
    <label for="urlIn">Recipe URL (Cookomix, Yummix, Thermomix blog, or any schema.org recipe site)</label>
    <input id="urlIn" placeholder="https://www.cookomix.com/recettes/...">
    <button id="btnParseUrl" type="button">Fetch &amp; Convert</button>
  </div>
  <div id="p-paste" class="card hide">
    <label for="pasteIn">Paste recipe text (FR/EN Thermomix notation: 20 min/100°C/reverse/speed 1, Varoma, Dough/2 min)</label>
    <textarea id="pasteIn" placeholder="Title&#10;Serves 4&#10;Ingredients:&#10;500 g carrots&#10;Method:&#10;1. Chop 5 sec/speed 5.&#10;2. Cook 20 min/100°C/speed 1."></textarea>
    <button id="btnParsePaste" type="button">Parse &amp; Convert</button>
  </div>
  <div id="p-json" class="card hide">
    <label for="jsonFile">Upload Camybrith / Cookidoo data.json file</label>
    <input type="file" id="jsonFile" accept=".json,application/json">
    <button id="btnImportJson" type="button">Import data.json</button>
  </div>
  <div id="p-mine" class="card hide">
    <div class="row" style="margin-bottom:8px"><strong>User Recipes on Robot</strong><button class="sec" id="btnRefresh" style="flex:0" type="button">Refresh</button></div>
    <div id="mineList"></div>
  </div>
  <div id="editor" class="card hide">
    <h2 id="editorHeading">Review &amp; Save to Robot</h2>
    <input type="hidden" id="eId">
    <label for="eTitle">Title</label><input id="eTitle">
    <div class="row">
      <div><label for="eCat">Category</label><input id="eCat"></div>
      <div><label for="eAuth">Author</label><input id="eAuth"></div>
      <div><label for="eServ">Servings</label><input id="eServ" type="number" min="0" max="99"></div>
      <div><label for="ePrep">Prep (min)</label><input id="ePrep" type="number" min="0"></div>
      <div><label for="eTot">Total (min)</label><input id="eTot" type="number" min="0"></div>
    </div>
    <div id="eImgWrap">
      <img id="eThumb" class="thumb hide" alt="Recipe photo">
      <div class="row">
        <div><label for="eImg">New Image URL (optional — downloaded onto robot)</label><input id="eImg"></div>
        <div style="flex:0 0 auto;align-self:end;margin-bottom:9px"><label><input type="checkbox" id="eRmImg" style="width:auto;margin-right:6px">Remove existing photo</label></div>
      </div>
    </div>
    <label for="eNotes">Notes</label><input id="eNotes">
    <label for="eIng">Ingredients (one per line)</label><textarea id="eIng"></textarea>
    <div id="draftStepsWrap">
      <label for="eSteps">Steps (one per line — Thermomix notation converted automatically)</label>
      <textarea id="eSteps"></textarea>
      <div class="row" style="margin-bottom:8px"><button class="sec" id="btnPreview" type="button">Refresh Conversion Preview</button></div>
      <div id="preview"></div>
    </div>
    <div id="structStepsWrap" class="hide">
      <div class="row" style="margin-bottom:6px"><strong>Structured Steps (lossless)</strong><button class="sec" id="btnAddStep" style="flex:0" type="button">+ Add Step</button></div>
      <div id="structSteps"></div>
    </div>
    <div class="row" style="margin-top:12px">
      <button id="btnSave" type="button">Save to Robot</button>
      <button class="sec" id="btnCancel" type="button">Cancel</button>
    </div>
  </div>
</div>
<script src="/app.js"></script>
</body>
</html>"""

        private const val APP_JS = """(function(){
'use strict';
let KEY = new URLSearchParams(location.search).get('code') || localStorage.getItem('toque_key') || '';
let editMode = 'draft'; // 'draft' | 'structured'
let currentTags = [];
let structData = [];
let draftPreviewFresh = true;

const $ = (id) => document.getElementById(id);

function showMsg(text, ok, elId) {
  const host = $(elId || 'status');
  host.textContent = '';
  if (!text) return;
  const div = document.createElement('div');
  div.className = 'msg ' + (ok ? 'ok' : 'err');
  div.textContent = text;
  host.appendChild(div);
}

async function api(path, opts) {
  const o = opts || {};
  const headers = Object.assign({ 'X-Toque-Code': KEY }, o.headers || {});
  const res = await fetch(path, Object.assign({}, o, { headers }));
  const data = await res.json().catch(() => ({ error: 'Invalid response' }));
  if (!res.ok) throw new Error(data.error || ('HTTP ' + res.status));
  return data;
}

async function login() {
  KEY = $('code').value.trim();
  try {
    await api('/api/recipes');
    localStorage.setItem('toque_key', KEY);
    $('auth').classList.add('hide');
    $('app').classList.remove('hide');
    showMsg('', true, 'authMsg');
    if (location.search.includes('code=')) history.replaceState(null, '', '/');
  } catch (e) {
    showMsg(e.message, false, 'authMsg');
  }
}

function selectTab(name) {
  ['url', 'paste', 'json', 'mine'].forEach((t) => $('p-' + t).classList.toggle('hide', t !== name));
  document.querySelectorAll('.tab').forEach((b) => {
    const on = b.dataset.tab === name;
    b.classList.toggle('on', on);
    b.classList.toggle('sec', !on);
  });
  showMsg('', true);
  if (name === 'mine') loadMine();
}

function renderPreview(steps) {
  const box = $('preview');
  box.textContent = '';
  (steps || []).forEach((s, i) => {
    const d = document.createElement('div');
    d.className = 'step';
    const strong = document.createElement('strong');
    strong.textContent = (i + 1) + '. ';
    d.appendChild(strong);
    d.appendChild(document.createTextNode(s.text || ''));
    const chips = document.createElement('div');
    if (s.machine) {
      const c = document.createElement('span');
      c.className = 'chip';
      c.textContent = s.machine;
      chips.appendChild(c);
    }
    if (s.weigh) {
      const c = document.createElement('span');
      c.className = 'chip w';
      c.textContent = 'Weigh ' + s.weigh;
      chips.appendChild(c);
    }
    if (s.review) {
      const c = document.createElement('span');
      c.className = 'chip r';
      c.textContent = 'Check on robot';
      chips.appendChild(c);
    }
    d.appendChild(chips);
    box.appendChild(d);
  });
}

function renderStructuredSteps() {
  const host = $('structSteps');
  host.textContent = '';
  const progs = [
    ['', '(no machine step)'],
    ['manuel', 'Manual'],
    ['petrir', 'Knead'],
    ['vapeur', 'Steam'],
    ['rissoler', 'Sear / Toast'],
    ['mixer', 'Mixer'],
    ['smoothie', 'Smoothie'],
    ['sous-vide', 'Sous-vide'],
    ['mijoter', 'Slow cook'],
    ['fermenter', 'Ferment'],
    ['turbo', 'Turbo']
  ];
  structData.forEach((st, idx) => {
    const card = document.createElement('div');
    card.className = 'step';
    const head = document.createElement('div');
    head.className = 'row';
    const lbl = document.createElement('strong');
    lbl.textContent = 'Step ' + (idx + 1);
    const delBtn = document.createElement('button');
    delBtn.type = 'button';
    delBtn.className = 'del';
    delBtn.style.flex = '0';
    delBtn.textContent = 'Remove';
    delBtn.addEventListener('click', () => { structData.splice(idx, 1); renderStructuredSteps(); });
    head.appendChild(lbl);
    head.appendChild(delBtn);
    card.appendChild(head);

    const txt = document.createElement('textarea');
    txt.style.minHeight = '64px';
    txt.value = st.text || '';
    txt.addEventListener('input', () => { st.text = txt.value; });
    card.appendChild(txt);

    const m = st.machine || {};
    const mRow = document.createElement('div');
    mRow.className = 'row';

    const pSel = document.createElement('select');
    progs.forEach(([key, label]) => {
      const opt = document.createElement('option');
      opt.value = key;
      opt.textContent = label;
      if ((m.program || '') === key) opt.selected = true;
      pSel.appendChild(opt);
    });
    pSel.addEventListener('change', () => {
      if (!pSel.value) st.machine = null;
      else st.machine = Object.assign({ program: pSel.value, seconds: 60, speed: 1, tempC: 0, reverse: false, accessory: 'blade', pulses: 0 }, st.machine || {}, { program: pSel.value });
      renderStructuredSteps();
    });
    mRow.appendChild(wrapField('Program', pSel));

    if (st.machine && st.machine.program) {
      if (st.machine.program === 'turbo') {
        const pul = numInput(st.machine.pulses || 1, 1, 20, (v) => { st.machine.pulses = v; });
        mRow.appendChild(wrapField('Pulses', pul));
      } else {
        mRow.appendChild(wrapField('Seconds', numInput(st.machine.seconds || 0, 0, 5940, (v) => { st.machine.seconds = v; })));
        mRow.appendChild(wrapField('Speed', numInput(st.machine.speed || 0, 0, 10, (v) => { st.machine.speed = v; })));
        mRow.appendChild(wrapField('Temp °C', numInput(st.machine.tempC || 0, 0, 130, (v) => { st.machine.tempC = v; })));
        const accSel = document.createElement('select');
        ['blade', 'whisk'].forEach((a) => {
          const o = document.createElement('option');
          o.value = a;
          o.textContent = a;
          if ((st.machine.accessory || 'blade') === a) o.selected = true;
          accSel.appendChild(o);
        });
        accSel.addEventListener('change', () => { st.machine.accessory = accSel.value; });
        mRow.appendChild(wrapField('Accessory', accSel));

        const rev = document.createElement('input');
        rev.type = 'checkbox';
        rev.style.width = 'auto';
        rev.checked = !!st.machine.reverse;
        rev.addEventListener('change', () => { st.machine.reverse = rev.checked; });
        mRow.appendChild(wrapField('Reverse', rev));
      }
    }
    card.appendChild(mRow);

    const wRow = document.createElement('div');
    wRow.className = 'row';
    const wG = numInput((st.weigh && st.weigh.grams) || 0, 0, 5000, (v) => {
      if (v > 0) st.weigh = Object.assign({ label: '' }, st.weigh || {}, { grams: v });
      else st.weigh = null;
    });
    const wL = document.createElement('input');
    wL.value = (st.weigh && st.weigh.label) || '';
    wL.placeholder = 'Weigh label (optional)';
    wL.addEventListener('input', () => {
      if (st.weigh) st.weigh.label = wL.value;
    });
    wRow.appendChild(wrapField('Weigh (g)', wG));
    wRow.appendChild(wrapField('Weigh label', wL));
    card.appendChild(wRow);

    host.appendChild(card);
  });
}

function wrapField(labelText, el) {
  const d = document.createElement('div');
  const l = document.createElement('label');
  l.textContent = labelText;
  d.appendChild(l);
  d.appendChild(el);
  return d;
}

function numInput(val, min, max, onChange) {
  const inp = document.createElement('input');
  inp.type = 'number';
  inp.min = String(min);
  inp.max = String(max);
  inp.value = String(val);
  inp.addEventListener('input', () => onChange(parseInt(inp.value, 10) || 0));
  return inp;
}

function openDraft(d) {
  editMode = 'draft';
  currentTags = [];
  draftPreviewFresh = true;
  $('editorHeading').textContent = 'Review & Save Imported Recipe';
  $('eId').value = '';
  $('eTitle').value = d.title || '';
  $('eCat').value = d.category || '';
  $('eAuth').value = d.author || '';
  $('eServ').value = d.servings || 0;
  $('ePrep').value = d.prepMinutes || 0;
  $('eTot').value = d.totalMinutes || 0;
  $('eImg').value = d.imageUrl || '';
  $('eRmImg').checked = false;
  $('eThumb').classList.add('hide');
  $('eNotes').value = '';
  $('eIng').value = (d.ingredients || []).join('\n');
  $('eSteps').value = (d.steps || []).join('\n');
  $('draftStepsWrap').classList.remove('hide');
  $('structStepsWrap').classList.add('hide');
  renderPreview(d.convertedSteps || []);
  $('editor').classList.remove('hide');
}

function openStructured(r) {
  editMode = 'structured';
  currentTags = r.tags || [];
  $('editorHeading').textContent = r.id ? 'Edit Recipe' : 'New Recipe';
  $('eId').value = r.id || '';
  $('eTitle').value = r.title || '';
  $('eCat').value = r.category || '';
  $('eAuth').value = r.author || '';
  $('eServ').value = r.servings || 0;
  $('ePrep').value = r.prepMinutes || 0;
  $('eTot').value = r.totalMinutes || 0;
  $('eImg').value = '';
  $('eRmImg').checked = false;
  $('eNotes').value = r.notes || '';
  const ingLines = [];
  (r.ingredients || []).forEach((g) => (g.items || []).forEach((it) => {
    ingLines.push([it.qty, it.unit, it.name].filter(Boolean).join(' '));
  }));
  $('eIng').value = ingLines.join('\n');
  if (r.id && r.image) {
    $('eThumb').src = '/api/recipes/' + encodeURIComponent(r.id) + '/image?code=' + encodeURIComponent(KEY) + '&t=' + Date.now();
    $('eThumb').classList.remove('hide');
  } else {
    $('eThumb').classList.add('hide');
  }
  structData = (r.steps || []).map((s) => ({
    text: s.text || '',
    machine: s.machine ? Object.assign({}, s.machine) : null,
    weigh: s.weigh ? Object.assign({}, s.weigh) : null,
    needsReview: !!s.needsReview,
    reviewAlone: !!s.reviewAlone,
  }));
  $('draftStepsWrap').classList.add('hide');
  $('structStepsWrap').classList.remove('hide');
  renderStructuredSteps();
  $('editor').classList.remove('hide');
}

async function parseUrl() {
  showMsg('Fetching page…', true);
  try {
    const d = await api('/api/parse-url', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ url: $('urlIn').value }) });
    showMsg('Parsed! Review the converted steps below, then Save to Robot.', true);
    openDraft(d);
  } catch (e) { showMsg(e.message, false); }
}

async function parsePaste() {
  try {
    const d = await api('/api/parse-text', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ text: $('pasteIn').value }) });
    showMsg('Parsed! Review the converted steps below, then Save to Robot.', true);
    openDraft(d);
  } catch (e) { showMsg(e.message, false); }
}

async function refreshPreview() {
  try {
    const payload = {
      title: $('eTitle').value,
      category: $('eCat').value,
      author: $('eAuth').value,
      servings: +$('eServ').value || 0,
      prepMinutes: +$('ePrep').value || 0,
      totalMinutes: +$('eTot').value || 0,
      ingredients: $('eIng').value.split('\n').map((x) => x.trim()).filter(Boolean),
      steps: $('eSteps').value.split('\n').map((x) => x.trim()).filter(Boolean),
    };
    const d = await api('/api/preview', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(payload) });
    renderPreview(d.convertedSteps || []);
    draftPreviewFresh = true;
    showMsg('Conversion preview updated.', true);
  } catch (e) { showMsg(e.message, false); }
}

async function saveRecipe() {
  if (editMode === 'draft' && !draftPreviewFresh) {
    await refreshPreview();
  }
  const base = {
    id: $('eId').value || undefined,
    title: $('eTitle').value,
    category: $('eCat').value,
    author: $('eAuth').value,
    servings: +$('eServ').value || 0,
    prepMinutes: +$('ePrep').value || 0,
    totalMinutes: +$('eTot').value || 0,
    imageUrl: $('eImg').value.trim(),
    removeImage: $('eRmImg').checked,
    notes: $('eNotes').value,
    tags: currentTags,
    ingredients: $('eIng').value.split('\n').map((x) => x.trim()).filter(Boolean),
  };
  if (editMode === 'structured') base.structuredSteps = structData;
  else base.steps = $('eSteps').value.split('\n').map((x) => x.trim()).filter(Boolean);

  try {
    const r = await api('/api/save', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(base) });
    const warn = r.warning ? ' Warning: ' + r.warning : '';
    showMsg('Saved "' + r.title + '" (' + r.steps + ' steps, ' + r.machineSteps + ' machine steps).' + warn, !r.warning);
    $('editor').classList.add('hide');
    loadMine();
  } catch (e) { showMsg(e.message, false); }
}

async function importJson() {
  const f = $('jsonFile').files[0];
  if (!f) { showMsg('Select a data.json file first.', false); return; }
  showMsg('Importing…', true);
  try {
    const txt = await f.text();
    const r = await api('/api/import-json', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: txt });
    showMsg('Imported ' + r.imported + ' recipes (' + r.skipped + ' skipped).', true);
    loadMine();
  } catch (e) { showMsg(e.message, false); }
}

async function loadMine() {
  try {
    const d = await api('/api/recipes');
    const host = $('mineList');
    host.textContent = '';
    if (!d.recipes || !d.recipes.length) {
      const p = document.createElement('p');
      p.textContent = 'No user recipes yet.';
      host.appendChild(p);
      return;
    }
    d.recipes.forEach((r) => {
      const row = document.createElement('div');
      row.className = 'item';
      const info = document.createElement('div');
      const strong = document.createElement('strong');
      strong.textContent = r.title;
      const meta = document.createElement('div');
      meta.style.color = 'var(--muted)';
      meta.style.fontSize = '.85rem';
      meta.textContent = r.steps + ' steps · ' + r.machineSteps + ' machine' + (r.category ? ' · ' + r.category : '');
      info.appendChild(strong);
      info.appendChild(meta);

      const btns = document.createElement('div');
      btns.className = 'btns';
      const editBtn = document.createElement('button');
      editBtn.type = 'button';
      editBtn.className = 'sec';
      editBtn.textContent = 'Edit';
      editBtn.addEventListener('click', async () => {
        try {
          const full = await api('/api/recipes/' + encodeURIComponent(r.id));
          openStructured(full);
          showMsg('', true);
        } catch (e) { showMsg(e.message, false); }
      });
      const delBtn = document.createElement('button');
      delBtn.type = 'button';
      delBtn.className = 'del';
      delBtn.textContent = 'Delete';
      delBtn.addEventListener('click', async () => {
        if (!confirm('Delete "' + r.title + '"?')) return;
        try {
          await api('/api/recipes/' + encodeURIComponent(r.id), { method: 'DELETE' });
          loadMine();
        } catch (e) { showMsg(e.message, false); }
      });
      btns.appendChild(editBtn);
      btns.appendChild(delBtn);
      row.appendChild(info);
      row.appendChild(btns);
      host.appendChild(row);
    });
  } catch (e) { showMsg(e.message, false); }
}

$('btnLogin').addEventListener('click', login);
document.querySelectorAll('.tab').forEach((b) => b.addEventListener('click', () => selectTab(b.dataset.tab)));
$('btnNew').addEventListener('click', () => openStructured({ title: '', servings: 4, ingredients: [], steps: [{ text: '', machine: null, weigh: null }] }));
$('btnParseUrl').addEventListener('click', parseUrl);
$('btnParsePaste').addEventListener('click', parsePaste);
$('btnImportJson').addEventListener('click', importJson);
$('btnRefresh').addEventListener('click', loadMine);
$('btnPreview').addEventListener('click', refreshPreview);
$('btnAddStep').addEventListener('click', () => { structData.push({ text: '', machine: null, weigh: null, needsReview: false }); renderStructuredSteps(); });
$('btnSave').addEventListener('click', saveRecipe);
$('btnCancel').addEventListener('click', () => $('editor').classList.add('hide'));
$('eSteps').addEventListener('input', () => { draftPreviewFresh = false; });
if (KEY) { $('code').value = KEY; login(); }
})();"""
    }
}
