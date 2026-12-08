package es.tiro.puntuacion.vision

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Blancos ISSF de 25 m (reglamento técnico ISSF, 6.3.4.4 y 6.3.4.5).
 * Los diámetros de los anillos se miden hasta el borde exterior de la línea,
 * así que un impacto vale el anillo cuya línea toca el borde del agujero.
 */
enum class TipoBlanco(
    val nombre: String,
    /** Radio de la zona negra (mm). Es lo que usa la app para situar y medir el blanco. */
    val radioNegroMm: Double,
    /** Valor de cada anillo y su radio exterior en mm, de mayor a menor valor. */
    val anillos: List<Pair<Int, Double>>,
    /** Radio del diez interior (mm). */
    val radioInteriorMm: Double,
) {
    PRECISION(
        "Precisión", 100.0,
        (10 downTo 1).map { it to (11 - it) * 25.0 },
        12.5,
    ),
    VELOCIDAD(
        "Velocidad", 250.0,
        listOf(10 to 50.0, 9 to 90.0, 8 to 130.0, 7 to 170.0, 6 to 210.0, 5 to 250.0),
        25.0,
    );

    val radioPuntuableMm get() = anillos.last().second

    /**
     * Valor de un impacto cuyo centro está a [distanciaMm] del centro del blanco.
     * Si el agujero toca la línea, cuenta el valor superior.
     */
    fun valor(distanciaMm: Double, calibreMm: Double): Int {
        val borde = distanciaMm - calibreMm / 2
        return anillos.firstOrNull { borde <= it.second }?.first ?: 0
    }

    fun interior(distanciaMm: Double, calibreMm: Double) = distanciaMm - calibreMm / 2 <= radioInteriorMm

    /** El agujero queda a menos de [margenMm] de una línea: conviene mirarlo con la galga. */
    fun cercaDeLinea(distanciaMm: Double, calibreMm: Double, margenMm: Double = 1.0): Boolean {
        val borde = distanciaMm - calibreMm / 2
        return anillos.any { abs(borde - it.second) < margenMm } || abs(borde - radioInteriorMm) < margenMm
    }
}

/** Qué blanco se usa en cada serie (empezando en 0) según la modalidad. null = no se puntúa con foto. */
fun blancoDeSerie(codigoModalidad: String, serie: Int): TipoBlanco? = when (codigoModalidad.uppercase()) {
    // 30 de precisión (6 series) + 30 de tiro rápido (6 series)
    "P25", "PFC25" -> if (serie < 6) TipoBlanco.PRECISION else TipoBlanco.VELOCIDAD
    "PV25" -> TipoBlanco.VELOCIDAD
    "PE25", "P9MM" -> TipoBlanco.PRECISION
    else -> null
}

/** Calibre del agujero: nombre y diámetro en mm. */
data class Calibre(val nombre: String, val mm: Double)

val CAL_22 = Calibre(".22 LR", 5.6)
val CALIBRES_FUEGO_CENTRAL = listOf(Calibre(".32", 7.9), Calibre(".38", 9.1), Calibre("9 mm", 9.0))

/** Calibres posibles en la modalidad; el primero es el que se usa por defecto. */
fun calibresDe(codigoModalidad: String): List<Calibre> = when (codigoModalidad.uppercase()) {
    "PFC25" -> CALIBRES_FUEGO_CENTRAL
    "P9MM" -> listOf(CALIBRES_FUEGO_CENTRAL[2]) + CALIBRES_FUEGO_CENTRAL.take(2)
    else -> listOf(CAL_22)
}

/**
 * Posición del blanco en la foto: elipse de la zona negra (en píxeles de la foto),
 * que corrige una ligera inclinación de la cámara.
 */
data class Elipse(val cx: Double, val cy: Double, val a: Double, val b: Double, val angulo: Double) {
    private val cos = kotlin.math.cos(angulo)
    private val sin = kotlin.math.sin(angulo)

    /** Píxel de la foto -> milímetros desde el centro del blanco. */
    fun aMm(x: Double, y: Double, radioNegroMm: Double): Pair<Double, Double> {
        val dx = x - cx
        val dy = y - cy
        val p = dx * cos + dy * sin
        val q = -dx * sin + dy * cos
        return (p * radioNegroMm / a) to (q * radioNegroMm / b)
    }

    /** Milímetros desde el centro -> píxel de la foto. */
    fun aPx(u: Double, v: Double, radioNegroMm: Double): Pair<Double, Double> {
        val p = u * a / radioNegroMm
        val q = v * b / radioNegroMm
        return (cx + p * cos - q * sin) to (cy + p * sin + q * cos)
    }

    fun pxPorMm(radioNegroMm: Double) = kotlin.math.sqrt(a * b) / radioNegroMm
}

/**
 * Una línea de anillo medida en la foto: elipse (cónica) en píxeles de la foto, con origen en
 * (ox, oy): a·x² + 2b·xy + c·y² − 2qx·x − 2qy·y + k = R² en los puntos de la línea.
 * Con varias se corrige la perspectiva y el papel doblado mejor que con una sola elipse.
 */
data class AnilloMedido(val radioMm: Double, val ox: Double, val oy: Double, val coef: List<Double>) {
    /** Distancia en mm al centro según este anillo (exacta cerca de la línea). */
    fun radio(x: Double, y: Double): Double {
        val dx = x - ox
        val dy = y - oy
        val v = coef[0] * dx * dx + 2 * coef[1] * dx * dy + coef[2] * dy * dy - 2 * coef[3] * dx - 2 * coef[4] * dy + coef[5]
        return kotlin.math.sqrt(kotlin.math.max(0.0, v))
    }
}

/** Distancia al centro (mm) usando los anillos medidos más próximos; si no hay, la elipse. */
fun distanciaMm(x: Double, y: Double, elipse: Elipse, tipo: TipoBlanco, anillos: List<AnilloMedido>): Double {
    if (anillos.size < 2) {
        val (u, v) = elipse.aMm(x, y, tipo.radioNegroMm)
        return hypot(u, v)
    }
    var sw = 0.0
    var sd = 0.0
    for (a in anillos) {
        val r = a.radio(x, y)
        val peso = 1.0 / ((kotlin.math.abs(r - a.radioMm) + 1.0) * (kotlin.math.abs(r - a.radioMm) + 1.0))
        sw += peso
        sd += peso * r
    }
    return sd / sw
}

data class Impacto(
    /** Centro en píxeles de la foto. */
    val x: Double,
    val y: Double,
    val distanciaMm: Double,
    val valor: Int,
    val interior: Boolean,
    /** Conviene que el árbitro lo mire: cerca de una línea, posible doble, forma rara... */
    val dudoso: Boolean,
    val manual: Boolean = false,
)

data class Deteccion(
    val tipo: TipoBlanco,
    val calibreMm: Double,
    val elipse: Elipse?,
    val impactos: List<Impacto>,
    val avisos: List<String>,
    val anillos: List<AnilloMedido> = emptyList(),
) {
    /** Crea un impacto en el punto de la foto que toca el árbitro. */
    fun impactoEn(x: Double, y: Double): Impacto? {
        val e = elipse ?: return null
        val d = distanciaMm(x, y, e, tipo, anillos)
        return Impacto(x, y, d, tipo.valor(d, calibreMm), tipo.interior(d, calibreMm),
            dudoso = false, manual = true)
    }

    /** Vuelve a calcular los valores con otro tipo de blanco (si el árbitro lo cambia). */
    fun conTipo(nuevo: TipoBlanco): Deteccion {
        val e = elipse ?: return copy(tipo = nuevo)
        // La zona negra medida es la misma: cambia la escala en mm.
        return copy(tipo = nuevo, impactos = impactos.map { i ->
            val (u, v) = e.aMm(i.x, i.y, nuevo.radioNegroMm)
            val d = hypot(u, v)
            i.copy(distanciaMm = d, valor = nuevo.valor(d, calibreMm), interior = nuevo.interior(d, calibreMm),
                dudoso = i.dudoso || nuevo.cercaDeLinea(d, calibreMm))
        })
    }
}
