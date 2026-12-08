package es.tiro.puntuacion.vision

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random

/** Dibuja fotos de blancos de prueba con impactos en posiciones conocidas (mm). */
object Sintetico {
    fun foto(
        tipo: TipoBlanco,
        impactos: List<Pair<Double, Double>>,
        calibreMm: Double = 5.6,
        ancho: Int = 2400,
        alto: Int = 2400,
        pxPorMm: Double = 3.6,
        aplastado: Double = 1.0,
        angulo: Double = 0.0,
        centro: Pair<Double, Double>? = null,
        luz: Double = 0.25,
        ruido: Double = 6.0,
        semilla: Int = 1,
    ): Gris {
        val rn = tipo.radioNegroMm
        val (cx, cy) = centro ?: (ancho / 2.0 to alto / 2.0)
        val e = Elipse(cx, cy, rn * pxPorMm, rn * pxPorMm * aplastado, angulo)
        val linea = if (tipo == TipoBlanco.PRECISION) 0.35 else 0.8
        val rAgujero = calibreMm / 2 * 0.9
        val rnd = Random(semilla)
        val base = IntArray(ancho * alto)
        for (y in 0 until alto) for (x in 0 until ancho) {
            val (u, v) = e.aMm(x + 0.5, y + 0.5, rn)
            val r = hypot(u, v)
            var c: Int
            if (abs(u) > 275 || abs(v) > 275) {
                c = 95
            } else {
                val negro = r < rn
                c = if (negro) 28 else 228
                val enLinea = tipo.anillos.any { abs(r - it.second) < linea / 2 } || abs(r - tipo.radioInteriorMm) < linea / 2
                if (enLinea) c = if (negro) 215 else 30
                if (tipo == TipoBlanco.VELOCIDAD && abs(v) < 2.5 && abs(u) in 100.0..225.0) c = 225
                // "números" de los anillos en la zona blanca (precisión)
                if (tipo == TipoBlanco.PRECISION && !negro) {
                    for (k in 1..6) {
                        val ry = 250 - (k - 1) * 25 - 12.5
                        val du = abs(u); val dv = abs(abs(v) - ry)
                        if ((abs(du - 2.0) < 0.35 && dv < 3.0) || (du < 2.0 && abs(dv - 3.0) < 0.35)) c = 40
                    }
                }
                for ((iu, iv) in impactos) {
                    val d = hypot(u - iu, v - iv)
                    if (d < rAgujero) {
                        c = if (hypot(iu, iv) < rn || negro) {
                            if (d > rAgujero - 0.9) 185 else 75
                        } else 50
                    }
                }
            }
            base[y * ancho + x] = c
        }
        // desenfoque ligero, luz desigual y ruido
        val px = ByteArray(ancho * alto)
        for (y in 0 until alto) for (x in 0 until ancho) {
            var s = 0; var n = 0
            for (j in -1..1) for (i in -1..1) {
                val xx = x + i; val yy = y + j
                if (xx in 0 until ancho && yy in 0 until alto) { s += base[yy * ancho + xx]; n++ }
            }
            val factor = 1 - luz + luz * (x.toDouble() / ancho + y.toDouble() / alto) / 2
            val v = (s.toDouble() / n * factor + rnd.nextDouble(-ruido, ruido)).toInt().coerceIn(0, 255)
            px[y * ancho + x] = v.toByte()
        }
        return Gris(ancho, alto, px)
    }
}
