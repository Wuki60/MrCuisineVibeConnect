package app.toque.core.ai

import app.toque.core.companion.HttpHandler
import app.toque.core.companion.HttpLimits
import app.toque.core.companion.HttpRequest
import app.toque.core.companion.HttpResponse
import app.toque.core.json.Json
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Une clé API est longue : plutôt que de la taper sur le robot, la personne la colle sur son téléphone,
 * dans une page servie par le robot sur le Wi-Fi de la maison (HTTP, sans TLS). La clé ne voyage donc
 * jamais en clair : le QR code affiché sur le robot porte un secret à usage unique dans le fragment de
 * l'adresse (« #… », jamais envoyé sur le réseau) ; la page chiffre la clé avec ce secret avant l'envoi.
 *
 * Chiffrement (le même ici et dans [SCRIPT], sans WebCrypto : absent d'une page HTTP) :
 * clés k_enc = HMAC(secret, "enc") et k_mac = HMAC(secret, "mac") ; flux = HMAC(k_enc, nonce ‖ compteur) ;
 * message = base64url(nonce ‖ clair ⊕ flux ‖ HMAC(k_mac, nonce ‖ chiffré)). HMAC-SHA-256 partout.
 *
 * Limite : protège d'une écoute du Wi-Fi, pas de quelqu'un qui modifierait la page en chemin.
 */
object AiKeyTransfer {
    const val SECRET_BYTES = 32
    const val NONCE_BYTES = 16
    private const val TAG_BYTES = 32
    /** Une clé : imprimable, sans espace, de longueur plausible (la même règle qu'à l'enregistrement). */
    fun plausible(key: String, min: Int = 20): Boolean = key.length in min..512 && key.all { it in '!'..'~' }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

    private fun stream(encKey: ByteArray, nonce: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArray(data.size)
        var block = ByteArray(0)
        for (i in data.indices) {
            if (i % 32 == 0) {
                val q = i / 32
                block = hmac(encKey, nonce + byteArrayOf((q ushr 24).toByte(), (q ushr 16).toByte(), (q ushr 8).toByte(), q.toByte()))
            }
            out[i] = (data[i].toInt() xor block[i % 32].toInt()).toByte()
        }
        return out
    }

    /** Ce que fait la page du téléphone (voir [SCRIPT]) ; ici pour les essais. */
    fun seal(secret: ByteArray, nonce: ByteArray, plain: String): String {
        require(secret.size == SECRET_BYTES && nonce.size == NONCE_BYTES)
        val body = nonce + stream(hmac(secret, "enc".toByteArray()), nonce, plain.toByteArray(Charsets.US_ASCII))
        return encode(body + hmac(hmac(secret, "mac".toByteArray()), body))
    }

    /** La clé contenue dans [message], ou null : mauvais secret, message abîmé ou qui n'est pas une clé (d'au moins [min] caractères). */
    fun open(secret: ByteArray, message: String, min: Int = 20): String? {
        if (secret.size != SECRET_BYTES) return null
        val bytes = decode(message.trim()) ?: return null
        if (bytes.size <= NONCE_BYTES + TAG_BYTES) return null
        val body = bytes.copyOfRange(0, bytes.size - TAG_BYTES)
        val tag = bytes.copyOfRange(bytes.size - TAG_BYTES, bytes.size)
        if (!java.security.MessageDigest.isEqual(tag, hmac(hmac(secret, "mac".toByteArray()), body))) return null
        val nonce = body.copyOfRange(0, NONCE_BYTES)
        val plain = stream(hmac(secret, "enc".toByteArray()), nonce, body.copyOfRange(NONCE_BYTES, body.size))
        val key = String(plain, Charsets.US_ASCII)
        plain.fill(0)
        return key.takeIf { plausible(it, min) }
    }

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    /** Base64 « url », sans remplissage (java.util.Base64 n'existe pas sur Android 6). */
    fun encode(bytes: ByteArray): String {
        val sb = StringBuilder((bytes.size * 4 + 2) / 3)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 255
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 255 else 0
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 255 else 0
            sb.append(ALPHABET[b0 shr 2]).append(ALPHABET[((b0 and 3) shl 4) or (b1 shr 4)])
            if (i + 1 < bytes.size) sb.append(ALPHABET[((b1 and 15) shl 2) or (b2 shr 6)])
            if (i + 2 < bytes.size) sb.append(ALPHABET[b2 and 63])
            i += 3
        }
        return sb.toString()
    }

    fun decode(text: String): ByteArray? {
        if (text.length % 4 == 1 || text.length > 4096) return null
        val out = java.io.ByteArrayOutputStream(text.length * 3 / 4)
        var buffer = 0
        var bits = 0
        for (ch in text) {
            val v = ALPHABET.indexOf(ch)
            if (v < 0) return null
            buffer = (buffer shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buffer shr bits) and 255)
            }
        }
        return out.toByteArray()
    }

    /**
     * Le chiffrement côté téléphone, en JavaScript ancien (tout navigateur) : SHA-256 et HMAC écrits ici,
     * puisque WebCrypto n'existe pas dans une page HTTP. `toqueSeal(secret, nonce, texte)` rend le message.
     */
    const val SCRIPT = """
var K=[0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2];
function sha256(m){
  var h=[0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19];
  var b=m.slice(0),bits=m.length*8,w=[],i,j;
  b.push(0x80);
  while(b.length%64!==56)b.push(0);
  b.push(0,0,0,0,(bits>>>24)&255,(bits>>>16)&255,(bits>>>8)&255,bits&255);
  for(i=0;i<b.length;i+=64){
    for(j=0;j<16;j++)w[j]=(b[i+4*j]<<24)|(b[i+4*j+1]<<16)|(b[i+4*j+2]<<8)|b[i+4*j+3];
    for(j=16;j<64;j++){
      var x=w[j-15],y=w[j-2];
      var s0=((x>>>7)|(x<<25))^((x>>>18)|(x<<14))^(x>>>3);
      var s1=((y>>>17)|(y<<15))^((y>>>19)|(y<<13))^(y>>>10);
      w[j]=(w[j-16]+s0+w[j-7]+s1)|0;
    }
    var a=h[0],c=h[1],d=h[2],e=h[3],f=h[4],g=h[5],p=h[6],q=h[7];
    for(j=0;j<64;j++){
      var S1=((f>>>6)|(f<<26))^((f>>>11)|(f<<21))^((f>>>25)|(f<<7));
      var t1=(q+S1+((f&g)^(~f&p))+K[j]+w[j])|0;
      var S0=((a>>>2)|(a<<30))^((a>>>13)|(a<<19))^((a>>>22)|(a<<10));
      var t2=(S0+((a&c)^(a&d)^(c&d)))|0;
      q=p;p=g;g=f;f=(e+t1)|0;e=d;d=c;c=a;a=(t1+t2)|0;
    }
    h[0]=(h[0]+a)|0;h[1]=(h[1]+c)|0;h[2]=(h[2]+d)|0;h[3]=(h[3]+e)|0;h[4]=(h[4]+f)|0;h[5]=(h[5]+g)|0;h[6]=(h[6]+p)|0;h[7]=(h[7]+q)|0;
  }
  var out=[];
  for(i=0;i<8;i++)out.push((h[i]>>>24)&255,(h[i]>>>16)&255,(h[i]>>>8)&255,h[i]&255);
  return out;
}
function hmac(k,m){
  if(k.length>64)k=sha256(k);
  var i=[],o=[],n,v;
  for(n=0;n<64;n++){v=k[n]||0;i.push(v^0x36);o.push(v^0x5c);}
  return sha256(o.concat(sha256(i.concat(m))));
}
var B64="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
function b64e(a){
  var s="",i,b0,b1,b2;
  for(i=0;i<a.length;i+=3){
    b0=a[i];b1=i+1<a.length?a[i+1]:0;b2=i+2<a.length?a[i+2]:0;
    s+=B64.charAt(b0>>2)+B64.charAt(((b0&3)<<4)|(b1>>4));
    if(i+1<a.length)s+=B64.charAt(((b1&15)<<2)|(b2>>6));
    if(i+2<a.length)s+=B64.charAt(b2&63);
  }
  return s;
}
function b64d(s){
  var out=[],buf=0,bits=0,i,v;
  for(i=0;i<s.length;i++){
    v=B64.indexOf(s.charAt(i));
    if(v<0)return null;
    buf=((buf<<6)|v)&0xffff;bits+=6;
    if(bits>=8){bits-=8;out.push((buf>>bits)&255);}
  }
  return out;
}
function toqueSeal(secret,nonce,text){
  var p=[],i,ch,blk,c=[],n;
  for(i=0;i<text.length;i++){ch=text.charCodeAt(i);if(ch<33||ch>126)return null;p.push(ch);}
  var ek=hmac(secret,[101,110,99]),mk=hmac(secret,[109,97,99]);
  for(i=0;i<p.length;i++){
    if(i%32===0){n=i/32;blk=hmac(ek,nonce.concat([(n>>>24)&255,(n>>>16)&255,(n>>>8)&255,n&255]));}
    c.push(p[i]^blk[i%32]);
  }
  var body=nonce.concat(c);
  return b64e(body.concat(hmac(mk,body)));
}
"""
}

/** Les phrases de la page du téléphone, déjà traduites. */
class AiKeyPageTexts(
    val title: String,
    val intro: String,
    val field: String,
    val show: String,
    val send: String,
    val sending: String,
    val done: String,
    val failed: String,
    val invalid: String,
    val expired: String,
    /** L'adresse a été essayée, sans succès ([AiKeyOffer.Kind.ADDRESS]). */
    val refused: String = failed,
)

/**
 * Une offre de réception de clé : une adresse au hasard ([id]), un secret, une durée. Elle sert la page,
 * reçoit un seul message chiffré, le déchiffre et remet la clé à [onKey] (vrai : enregistrée) ; puis elle
 * se ferme. Elle se ferme aussi à l'échéance ([now] ≥ [until]) et après [MAX_FAILURES] messages illisibles.
 * Rien de la clé n'est renvoyé ni journalisé.
 *
 * Le même chemin sert à une adresse ([Kind.ADDRESS]) : visible pendant la saisie, et que [onKey] peut refuser
 * sans fermer l'offre, pour la corriger sur le téléphone.
 */
class AiKeyOffer(
    val id: String,
    private val secret: ByteArray,
    private val texts: AiKeyPageTexts,
    private val until: Long,
    private val now: () -> Long,
    private val kind: Kind = Kind.KEY,
    private val onKey: (String) -> Boolean,
) : HttpHandler {
    /** Ce que le téléphone envoie ; [min] : la longueur à partir de laquelle c'est plausible. */
    enum class Kind(val min: Int) { KEY(20), ADDRESS(8) }

    private var failures = 0
    private var finished = false
    private var left = false

    /** L'offre a servi (clé reçue), ou elle est épuisée. */
    @get:Synchronized val closed: Boolean get() = finished || failures >= MAX_FAILURES || now() >= until

    /** Ferme l'offre (écran quitté) : plus aucun message n'est accepté. */
    @Synchronized fun close() { finished = true; left = true }

    /** L'adresse du QR code : le secret reste dans le fragment, que le navigateur n'envoie pas. */
    fun url(address: String, port: Int): String = "http://$address:$port/k/$id#" + AiKeyTransfer.encode(secret)

    override fun maxBodyBytes(method: String, segments: List<String>, headers: Map<String, String>): Int = MAX_BODY

    override fun handle(request: HttpRequest): HttpResponse {
        if (request.segments != listOf("k", id)) return plain(404, "Not found")
        return when (request.method) {
            "GET" -> if (closed) page(410, expired()) else page(200, form())
            "POST" -> receive(request.bodyText)
            else -> plain(405, "Method not allowed")
        }
    }

    private fun receive(message: String): HttpResponse {
        val key = synchronized(this) {
            if (closed) return answer(410, false)
            val key = AiKeyTransfer.open(secret, message, kind.min)
            if (key == null) {
                failures++
                return answer(400, false)
            }
            // Un seul essai d'enregistrement à la fois ; pour une clé, un seul tout court : le secret ne sert pas deux fois.
            finished = true
            key
        }
        // Hors du verrou : essayer une adresse prend des secondes, et close() vient du fil de l'interface.
        val ok = onKey(key)
        if (kind == Kind.KEY) return if (ok) answer(200, true) else answer(500, false)
        return synchronized(this) {
            when {
                left -> answer(410, false)
                ok -> answer(200, true)
                else -> {
                    failures++
                    finished = false
                    answer(422, false)
                }
            }
        }
    }

    private fun answer(status: Int, ok: Boolean) = HttpResponse(status, "application/json; charset=utf-8",
        Json.write(mapOf("ok" to ok)).toByteArray(Charsets.UTF_8), NO_STORE)
    private fun plain(status: Int, text: String) = HttpResponse(status, "text/plain; charset=utf-8", text.toByteArray(Charsets.UTF_8), NO_STORE)
    private fun page(status: Int, html: String) = HttpResponse(status, "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8), NO_STORE)

    private fun html(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    /** Une phrase comme littéral JavaScript ; « < » échappé pour ne jamais fermer la balise du script. */
    private fun js(s: String) = Json.write(s).replace("<", "\\u003c")

    private fun head() = "<!doctype html><html><head><meta charset=\"utf-8\">" +
        "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><meta name=\"referrer\" content=\"no-referrer\">" +
        "<title>${html(texts.title)}</title><style>" +
        "body{font-family:-apple-system,Roboto,Helvetica,Arial,sans-serif;background:#101826;color:#f2f4f8;margin:0;padding:24px;font-size:17px;line-height:1.4}" +
        "h1{font-size:24px;font-weight:500;margin:8px 0 12px}p{color:#b6bfcc;margin:0 0 16px}" +
        "input[type=password],input[type=text]{width:100%;box-sizing:border-box;font-size:17px;padding:14px;border-radius:14px;border:1px solid #3a475c;background:#1a2436;color:#f2f4f8}" +
        "label{display:block;margin:12px 0 18px;color:#b6bfcc}" +
        "button{width:100%;font-size:19px;padding:15px;border:0;border-radius:28px;background:#ff8a3d;color:#1a1208;font-weight:500}" +
        "button:disabled{opacity:.5}#m{margin-top:18px;color:#f2f4f8;font-size:19px}</style></head><body>"

    private fun expired() = head() + "<h1>${html(texts.title)}</h1><p id=\"m\">${html(texts.expired)}</p></body></html>"

    private fun form() = head() + "<h1>${html(texts.title)}</h1><p>${html(texts.intro)}</p>" +
        "<input id=\"k\" type=\"${if (kind == Kind.KEY) "password" else "text"}\" autocomplete=\"off\" autocapitalize=\"off\" autocorrect=\"off\" spellcheck=\"false\" placeholder=\"${html(texts.field)}\">" +
        (if (kind == Kind.KEY) "<label><input id=\"s\" type=\"checkbox\"> ${html(texts.show)}</label>" else "<p></p>") +
        "<button id=\"b\">${html(texts.send)}</button><p id=\"m\"></p><script>(function(){" + AiKeyTransfer.SCRIPT +
        "var T={sending:${js(texts.sending)},done:${js(texts.done)},failed:${js(texts.failed)},invalid:${js(texts.invalid)},expired:${js(texts.expired)},refused:${js(texts.refused)}},MIN=${kind.min},KEY=${kind == Kind.KEY};" + PAGE_SCRIPT +
        "})();</script></body></html>"

    companion object {
        const val MAX_FAILURES = 5
        const val MAX_BODY = 2048
        /** Durée de vie d'une offre. */
        const val VALID_MS = 5 * 60_000L
        /**
         * Bornes du petit serveur qui porte une offre : une page, un message court, peu de connexions.
         * Aucune place réservée : personne n'est authentifié ici.
         */
        fun limits() = HttpLimits(maxHeaderBytes = 4 * 1024, maxHeaderCount = 48, maxBodyBytes = MAX_BODY,
            maxConnections = 6, maxPerClient = 4, reservedForTrusted = 0, maxLongPollMs = 1_000, handlerDeadlineMs = 15_000)
        private val NO_STORE = mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff")

        private const val PAGE_SCRIPT = """
var k=document.getElementById("k"),b=document.getElementById("b"),m=document.getElementById("m"),s=document.getElementById("s");
var secret=b64d((location.hash||"").slice(1));
try{history.replaceState(null,"",location.pathname);}catch(e){}
function off(t){m.textContent=t;b.disabled=true;k.disabled=true;}
if(!secret||secret.length!==32)off(T.expired);
if(s)s.onclick=function(){k.type=s.checked?"text":"password";};
b.onclick=function(){
  // Dans une adresse, une espace ou un accent se code ; dans une clé, une espace vient du collage.
  var text=KEY?(k.value||"").replace(/\s+/g,""):(k.value||"").replace(/^\s+|\s+$/g,"").replace(/[^!-~]+/g,encodeURIComponent);
  var nonce=[],i,r;
  if(window.crypto&&window.crypto.getRandomValues){r=new Uint8Array(16);window.crypto.getRandomValues(r);for(i=0;i<16;i++)nonce.push(r[i]);}
  else for(i=0;i<16;i++)nonce.push(Math.floor(Math.random()*256));
  var msg=text.length>=MIN&&text.length<=512?toqueSeal(secret,nonce,text):null;
  if(!msg){m.textContent=T.invalid;return;}
  b.disabled=true;m.textContent=T.sending;
  var x=new XMLHttpRequest();
  x.open("POST",location.pathname,true);
  x.setRequestHeader("Content-Type","text/plain");
  x.onreadystatechange=function(){
    if(x.readyState!==4)return;
    if(x.status===200){k.value="";off(T.done);}
    else if(x.status===410){k.value="";off(T.expired);}
    else{m.textContent=x.status===422?T.refused:T.failed;b.disabled=false;}
  };
  x.send(msg);
};
"""
    }
}
