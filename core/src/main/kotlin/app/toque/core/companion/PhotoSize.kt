package app.toque.core.companion

/**
 * Taille des photos de recettes envoyées par un téléphone. La tablette n'a qu'1 Go de mémoire : le robot lit
 * l'image réduite d'un facteur entier (le décodeur d'Android ne la charge alors qu'à la taille utile), puis la
 * ramène à [MAX_SIDE] pixels sur son grand côté avant de l'enregistrer en JPEG. Jamais agrandie.
 */
object PhotoSize {
    /** Grand côté de la photo enregistrée (l'écran du robot fait 1280 × 800). */
    const val MAX_SIDE = 1280
    /** Au-delà, l'image est refusée sans être décodée (bombe de décompression). */
    const val MAX_SOURCE_SIDE = 16_384
    const val MAX_SOURCE_PIXELS = 64_000_000L
    /** Qualité JPEG de la photo enregistrée. */
    const val JPEG_QUALITY = 85

    /** Dimensions lues dans l'en-tête de l'image : plausibles et pas démesurées ? */
    fun accepts(width: Int, height: Int): Boolean =
        width > 0 && height > 0 && width <= MAX_SOURCE_SIDE && height <= MAX_SOURCE_SIDE && width.toLong() * height <= MAX_SOURCE_PIXELS

    /** Plus grande puissance de deux qui laisse le grand côté décodé à [MAX_SIDE] pixels ou plus (BitmapFactory.Options.inSampleSize). */
    fun sampleSize(width: Int, height: Int): Int {
        val side = maxOf(width, height)
        var s = 1
        while (side / (s * 2) >= MAX_SIDE) s *= 2
        return s
    }

    /** Dimensions de la photo enregistrée : le grand côté ramené à [MAX_SIDE], les proportions gardées, jamais d'agrandissement. */
    fun fit(width: Int, height: Int): Pair<Int, Int> {
        val side = maxOf(width, height)
        if (side <= MAX_SIDE) return width to height
        val scale = MAX_SIDE.toDouble() / side
        return maxOf(1, Math.round(width * scale).toInt()) to maxOf(1, Math.round(height * scale).toInt())
    }
}
