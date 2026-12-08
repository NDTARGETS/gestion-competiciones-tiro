package es.tiro.puntuacion.vision

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Imagen en escala de grises (0 = negro, 255 = blanco). */
class Gris(val ancho: Int, val alto: Int, val px: ByteArray) {
    init { require(px.size == ancho * alto) }
    fun at(x: Int, y: Int) = px[y * ancho + x].toInt() and 0xFF

    /** Reduce la imagen promediando bloques de [f] x [f] píxeles de la zona indicada. */
    fun reducir(f: Int, x0: Int = 0, y0: Int = 0, x1: Int = ancho, y1: Int = alto): Gris {
        val w = max(1, (x1 - x0) / f)
        val h = max(1, (y1 - y0) / f)
        val out = ByteArray(w * h)
        val area = f * f
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0
            val bx = x0 + x * f
            val by = y0 + y * f
            for (j in 0 until f) {
                val fila = (by + j) * ancho
                for (i in 0 until f) s += px[fila + bx + i].toInt() and 0xFF
            }
            out[y * w + x] = (s / area).toByte()
        }
        return Gris(w, h, out)
    }

    companion object {
        /** A partir de píxeles ARGB (como los de un Bitmap de Android). */
        fun deArgb(ancho: Int, alto: Int, argb: IntArray): Gris {
            val out = ByteArray(ancho * alto)
            for (i in argb.indices) {
                val c = argb[i]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                out[i] = ((r * 77 + g * 150 + b * 29) shr 8).toByte()
            }
            return Gris(ancho, alto, out)
        }
    }
}

/**
 * Detecta el blanco y los impactos en una foto.
 *
 * 1. Busca la zona negra (la mancha oscura más grande y redonda) en una versión reducida.
 * 2. Recorta el blanco de la foto original a unos 3 px por mm y vuelve a medir la zona negra
 *    con precisión: centro, ejes e inclinación (elipse).
 * 3. Sabiendo dónde debería haber negro y dónde blanco, marca los puntos que no encajan:
 *    oscuros sobre el blanco, claros (papel roto) sobre el negro.
 * 4. Limpia líneas, números y ruido con operaciones morfológicas y se queda con las manchas del
 *    tamaño de un agujero. Una mancha mucho mayor se trata como impactos superpuestos.
 * 5. Puntúa cada agujero por su distancia al centro con el calibre de la modalidad.
 */
object Detector {
    private const val PX_POR_MM_OBJETIVO = 3.0

    fun detectar(foto: Gris, tipo: TipoBlanco, calibreMm: Double, disparosEsperados: Int = 5): Deteccion {
        val avisos = mutableListOf<String>()
        val sinBlanco = Deteccion(tipo, calibreMm, null, emptyList(),
            listOf("No encuentro el blanco. Encuádralo entero dentro de la guía, de frente y sin sombras."))

        // 1. Localización aproximada
        val f1 = max(1, ceil(max(foto.ancho, foto.alto) / 900.0).toInt())
        val peq = foto.reducir(f1)
        val aprox = buscarNegro(peq, null) ?: return sinBlanco
        val elipseAprox = aprox.escalar(f1.toDouble(), 0.0, 0.0)

        // 2. Recorte a resolución de trabajo
        val pxmm = elipseAprox.pxPorMm(tipo.radioNegroMm)
        val g = max(1, (pxmm / PX_POR_MM_OBJETIVO).toInt())
        val radioRecorteMm = tipo.radioPuntuableMm + 35.0
        val rPx = radioRecorteMm * pxmm * max(elipseAprox.a, elipseAprox.b) / sqrt(elipseAprox.a * elipseAprox.b)
        val x0 = max(0, (elipseAprox.cx - rPx).toInt())
        val y0 = max(0, (elipseAprox.cy - rPx).toInt())
        val x1 = min(foto.ancho, (elipseAprox.cx + rPx).toInt())
        val y1 = min(foto.alto, (elipseAprox.cy + rPx).toInt())
        val rec = foto.reducir(g, x0, y0, x1, y1)
        val centroRec = ((elipseAprox.cx - x0) / g) to ((elipseAprox.cy - y0) / g)
        val eRec = buscarNegro(rec, centroRec) ?: return sinBlanco
        val elipse = eRec.escalar(g.toDouble(), x0.toDouble(), y0.toDouble())
        if (eRec.b / eRec.a < 0.8) avisos += "La foto está muy inclinada: hazla más de frente."
        val bordes = listOf(1.0 to 0.0, -1.0 to 0.0, 0.0 to 1.0, 0.0 to -1.0).map { (du, dv) ->
            elipse.aPx(du * tipo.radioPuntuableMm, dv * tipo.radioPuntuableMm, tipo.radioNegroMm)
        }
        if (bordes.any { (bx, by) -> bx < 0 || by < 0 || bx >= foto.ancho || by >= foto.alto })
            avisos += "Parte del blanco queda fuera de la foto."

        // 3. Puntos anómalos
        val pxmmRec = eRec.pxPorMm(tipo.radioNegroMm)
        val agujeroPx = calibreMm * 0.9 * pxmmRec
        val (anomalos, contraste, zonaNegra) = anomalias(rec, eRec, tipo, calibreMm)
        if (contraste < 40) avisos += "Hay poco contraste. Mejora la luz o evita reflejos."

        // 4. Limpieza
        val w = rec.ancho
        val h = rec.alto
        val areaAgujero = PI * (agujeroPx / 2) * (agujeroPx / 2)
        var m = Morfo.cerrar(anomalos, w, h, max(1, (agujeroPx * 0.12).roundToInt()))
        // Solo dentro del negro: allí el agujero se ve como un anillo de papel roto
        val relleno = Morfo.rellenarHuecos(m, w, h, (areaAgujero * 1.5).toInt())
        for (i in m.indices) if (relleno[i] && zonaNegra[i]) m[i] = true
        m = Morfo.abrir(m, w, h, max(1, (agujeroPx * 0.22).roundToInt()))

        // 5. Manchas -> impactos
        val impactos = mutableListOf<Impacto>()
        for (c in Morfo.componentes(m, w, h)) {
            val area = c.area.toDouble()
            if (area < areaAgujero * 0.35) continue
            if (area > areaAgujero * 9) continue // sombra, pegatina o similar
            val elong = c.elongacion()
            // Líneas largas (p. ej. las líneas blancas de puntería del blanco de velocidad)
            if (elong > 3.5 && area > areaAgujero * 2.5) continue
            val n = (area / (areaAgujero * 0.95)).roundToInt().coerceIn(1, 5)
            val centros = if (n == 1) listOf(c.cx to c.cy) else c.dividir(n)
            for ((cx, cy) in centros) {
                val fx = x0 + (cx + 0.5) * g
                val fy = y0 + (cy + 0.5) * g
                val (u, v) = elipse.aMm(fx, fy, tipo.radioNegroMm)
                val d = hypot(u, v)
                if (d > tipo.radioPuntuableMm + calibreMm + 15) continue
                impactos += Impacto(
                    fx, fy, d, tipo.valor(d, calibreMm), tipo.interior(d, calibreMm),
                    dudoso = n > 1 || (n == 1 && elong > 1.8) || tipo.cercaDeLinea(d, calibreMm),
                )
            }
        }
        impactos.sortWith(compareByDescending<Impacto> { it.valor }.thenBy { it.distanciaMm })
        when {
            impactos.size < disparosEsperados -> avisos +=
                "He encontrado ${impactos.size} de $disparosEsperados impactos. Si falta alguno, tócalo en la foto; si fue fuera, se anotará 0."
            impactos.size > disparosEsperados -> avisos +=
                "He encontrado ${impactos.size} impactos y la serie es de $disparosEsperados. Quita los que sobren tocándolos."
        }
        return Deteccion(tipo, calibreMm, elipse, impactos, avisos)
    }

    /** Zona negra: componente oscura grande y redonda. Si hay [cerca], la más próxima a ese punto. */
    internal fun buscarNegro(img: Gris, cerca: Pair<Double, Double>?): Elipse? {
        val w = img.ancho
        val h = img.alto
        val t = otsu(img.px)
        var oscuro = BooleanArray(w * h) { (img.px[it].toInt() and 0xFF) < t }
        // Cerrar las líneas blancas de los anillos dentro del negro
        oscuro = Morfo.cerrar(oscuro, w, h, max(1, min(w, h) / 300))
        val total = w.toDouble() * h
        var mejor: Elipse? = null
        var mejorNota = Double.NEGATIVE_INFINITY
        for (c in Morfo.componentes(oscuro, w, h, conPixeles = true)) {
            if (c.area < total * 0.004) continue
            if (c.x0 == 0 || c.y0 == 0 || c.x1 == w - 1 || c.y1 == h - 1) continue
            val lleno = c.rellena(w)
            val e = lleno.elipse() ?: continue
            val solidez = lleno.area / (PI * e.a * e.b)
            if (solidez < 0.85 || solidez > 1.12) continue
            if (e.b / e.a < 0.55) continue
            val nota = if (cerca != null) -hypot(e.cx - cerca.first, e.cy - cerca.second) else lleno.area.toDouble()
            if (nota > mejorNota) { mejorNota = nota; mejor = e }
        }
        return mejor
    }

    /** Marca los píxeles que no encajan con el blanco esperado. Devuelve también el contraste. */
    private fun anomalias(img: Gris, e: Elipse, tipo: TipoBlanco, calibreMm: Double): Triple<BooleanArray, Int, BooleanArray> {
        val w = img.ancho
        val h = img.alto
        val t = otsu(img.px)
        val pxmm = e.pxPorMm(tipo.radioNegroMm)
        // Medias locales de negro y de blanco en bloques de ~8 mm (para luz desigual)
        val bloque = max(4, (8 * pxmm).toInt())
        val gw = (w + bloque - 1) / bloque
        val gh = (h + bloque - 1) / bloque
        val sN = LongArray(gw * gh); val cN = IntArray(gw * gh)
        val sB = LongArray(gw * gh); val cB = IntArray(gw * gh)
        var tN = 0L; var nN = 0; var tB = 0L; var nB = 0
        for (y in 0 until h) for (x in 0 until w) {
            val v = img.at(x, y)
            val k = (y / bloque) * gw + x / bloque
            if (v < t) { sN[k] += v.toLong(); cN[k]++; tN += v; nN++ } else { sB[k] += v.toLong(); cB[k]++; tB += v; nB++ }
        }
        val negroGlobal = if (nN > 0) (tN / nN).toInt() else 30
        val blancoGlobal = if (nB > 0) (tB / nB).toInt() else 220
        val radio = 3 // bloques alrededor (~56 mm de ventana)
        fun media(s: LongArray, c: IntArray, bx: Int, by: Int, defecto: Int): Int {
            var ss = 0L; var cc = 0
            for (j in max(0, by - radio)..min(gh - 1, by + radio)) for (i in max(0, bx - radio)..min(gw - 1, bx + radio)) {
                ss += s[j * gw + i]; cc += c[j * gw + i]
            }
            return if (cc > bloque * bloque) (ss / cc).toInt() else defecto
        }
        val locN = IntArray(gw * gh)
        val locB = IntArray(gw * gh)
        for (by in 0 until gh) for (bx in 0 until gw) {
            locN[by * gw + bx] = media(sN, cN, bx, by, negroGlobal)
            locB[by * gw + bx] = media(sB, cB, bx, by, blancoGlobal)
        }
        val rNegro = tipo.radioNegroMm
        val rMax = tipo.radioPuntuableMm + calibreMm + 15
        val out = BooleanArray(w * h)
        val zonaNegra = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val (u, v) = e.aMm(x.toDouble(), y.toDouble(), rNegro)
            val r = hypot(u, v)
            zonaNegra[y * w + x] = r < rNegro
            if (r > rMax) continue
            val k = (y / bloque) * gw + x / bloque
            val n = locN[k]
            val b = locB[k]
            val c = max(20, b - n)
            val g = img.at(x, y)
            out[y * w + x] = if (r < rNegro) g > n + c * 0.38 else g < b - c * 0.45
        }
        return Triple(out, blancoGlobal - negroGlobal, zonaNegra)
    }

    internal fun otsu(px: ByteArray): Int {
        val hist = IntArray(256)
        for (b in px) hist[b.toInt() and 0xFF]++
        val total = px.size.toDouble()
        var suma = 0.0
        for (i in 0..255) suma += i * hist[i].toDouble()
        var sB = 0.0; var wB = 0.0; var mejor = 0.0; var umbral = 128
        for (i in 0..255) {
            wB += hist[i]
            if (wB == 0.0) continue
            val wF = total - wB
            if (wF == 0.0) break
            sB += i * hist[i].toDouble()
            val mB = sB / wB
            val mF = (suma - sB) / wF
            val entre = wB * wF * (mB - mF) * (mB - mF)
            if (entre > mejor) { mejor = entre; umbral = i + 1 }
        }
        return umbral
    }

    private fun Elipse.escalar(f: Double, dx: Double, dy: Double) =
        Elipse(dx + (cx + 0.5) * f, dy + (cy + 0.5) * f, a * f, b * f, angulo)
}

/** Lista de enteros sin cajas (las manchas grandes tienen millones de píxeles). */
internal class ListaInt {
    private var datos = IntArray(64)
    private var n = 0
    fun add(v: Int) {
        if (n == datos.size) datos = datos.copyOf(n * 2)
        datos[n++] = v
    }
    fun aArray(): IntArray = datos.copyOf(n)
}

/** Operaciones sobre máscaras binarias. */
internal object Morfo {
    class Componente(
        val area: Int, val cx: Double, val cy: Double,
        val sxx: Double, val syy: Double, val sxy: Double,
        val x0: Int, val y0: Int, val x1: Int, val y1: Int,
        val pixeles: IntArray?, private val anchoImg: Int,
    ) {
        fun elipse(): Elipse? {
            if (area < 5) return null
            val m = (sxx + syy) / 2
            val d = sqrt(((sxx - syy) / 2) * ((sxx - syy) / 2) + sxy * sxy)
            val l1 = m + d
            val l2 = m - d
            if (l2 <= 0) return null
            return Elipse(cx, cy, 2 * sqrt(l1), 2 * sqrt(l2), 0.5 * atan2(2 * sxy, sxx - syy))
        }

        fun elongacion(): Double {
            val m = (sxx + syy) / 2
            val d = sqrt(((sxx - syy) / 2) * ((sxx - syy) / 2) + sxy * sxy)
            val l2 = m - d
            return if (l2 <= 1e-6) 99.0 else sqrt((m + d) / l2)
        }

        /** Rellena los huecos interiores (agujeros claros dentro del negro, líneas blancas...). */
        fun rellena(anchoImagen: Int): Componente {
            val px = pixeles ?: return this
            val bw = x1 - x0 + 3
            val bh = y1 - y0 + 3
            val dentro = BooleanArray(bw * bh)
            for (p in px) dentro[(p / anchoImagen - y0 + 1) * bw + (p % anchoImagen - x0 + 1)] = true
            val lleno = rellenarHuecos(dentro, bw, bh, Int.MAX_VALUE)
            return componentes(lleno, bw, bh, conPixeles = false).maxByOrNull { it.area }!!.let {
                Componente(it.area, it.cx + x0 - 1, it.cy + y0 - 1, it.sxx, it.syy, it.sxy,
                    x0, y0, x1, y1, null, anchoImagen)
            }
        }

        /** Divide la mancha en [n] agujeros (impactos superpuestos) con k-medias. */
        fun dividir(n: Int): List<Pair<Double, Double>> {
            val px = pixeles ?: return listOf(cx to cy)
            val e = elipse() ?: return List(n) { cx to cy }
            // Semillas repartidas a lo largo del eje mayor
            val ca = kotlin.math.cos(e.angulo)
            val sa = kotlin.math.sin(e.angulo)
            val cs = Array(n) { i ->
                val t = (i - (n - 1) / 2.0) / n * e.a
                doubleArrayOf(cx + t * ca, cy + t * sa)
            }
            repeat(15) {
                val sx = DoubleArray(n); val sy = DoubleArray(n); val cnt = IntArray(n)
                for (p in px) {
                    val x = (p % anchoImg).toDouble()
                    val y = (p / anchoImg).toDouble()
                    var k = 0; var dm = Double.MAX_VALUE
                    for (i in 0 until n) {
                        val dd = (x - cs[i][0]) * (x - cs[i][0]) + (y - cs[i][1]) * (y - cs[i][1])
                        if (dd < dm) { dm = dd; k = i }
                    }
                    sx[k] += x; sy[k] += y; cnt[k]++
                }
                for (i in 0 until n) if (cnt[i] > 0) { cs[i][0] = sx[i] / cnt[i]; cs[i][1] = sy[i] / cnt[i] }
            }
            return cs.map { it[0] to it[1] }
        }
    }

    fun componentes(m: BooleanArray, w: Int, h: Int, conPixeles: Boolean = true): List<Componente> {
        val visto = BooleanArray(m.size)
        val pila = IntArray(m.size)
        val lista = mutableListOf<Componente>()
        for (inicio in m.indices) {
            if (!m[inicio] || visto[inicio]) continue
            var tope = 0
            pila[tope++] = inicio
            visto[inicio] = true
            val miembros = if (conPixeles) ListaInt() else null
            var n = 0; var sx = 0.0; var sy = 0.0; var sxx = 0.0; var syy = 0.0; var sxy = 0.0
            var x0 = w; var y0 = h; var x1 = 0; var y1 = 0
            while (tope > 0) {
                val p = pila[--tope]
                val x = p % w
                val y = p / w
                miembros?.add(p)
                n++; sx += x; sy += y; sxx += x.toDouble() * x; syy += y.toDouble() * y; sxy += x.toDouble() * y
                if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val q = ny * w + nx
                    if (m[q] && !visto[q]) { visto[q] = true; pila[tope++] = q }
                }
            }
            val mx = sx / n
            val my = sy / n
            lista += Componente(n, mx, my, sxx / n - mx * mx, syy / n - my * my, sxy / n - mx * my,
                x0, y0, x1, y1, miembros?.aArray(), w)
        }
        return lista
    }

    /** Pone a true los huecos (zonas false sin salida al borde) de área como mucho [maxArea]. */
    fun rellenarHuecos(m: BooleanArray, w: Int, h: Int, maxArea: Int): BooleanArray {
        val inv = BooleanArray(m.size) { !m[it] }
        val out = m.copyOf()
        for (c in componentes(inv, w, h)) {
            if (c.x0 == 0 || c.y0 == 0 || c.x1 == w - 1 || c.y1 == h - 1) continue
            if (c.area > maxArea) continue
            c.pixeles?.forEach { out[it] = true }
        }
        return out
    }

    /** Dilatación (o erosión) con un cuadrado de lado 2r+1, en tiempo lineal. */
    private fun pasada(m: BooleanArray, w: Int, h: Int, r: Int, dilatar: Boolean): BooleanArray {
        val tmp = BooleanArray(m.size)
        val out = BooleanArray(m.size)
        val pref = IntArray(max(w, h) + 1)
        for (y in 0 until h) {
            for (x in 0 until w) pref[x + 1] = pref[x] + if (m[y * w + x]) 1 else 0
            for (x in 0 until w) {
                val a = max(0, x - r); val b = min(w - 1, x + r)
                val c = pref[b + 1] - pref[a]
                tmp[y * w + x] = if (dilatar) c > 0 else c == b - a + 1
            }
        }
        for (x in 0 until w) {
            for (y in 0 until h) pref[y + 1] = pref[y] + if (tmp[y * w + x]) 1 else 0
            for (y in 0 until h) {
                val a = max(0, y - r); val b = min(h - 1, y + r)
                val c = pref[b + 1] - pref[a]
                out[y * w + x] = if (dilatar) c > 0 else c == b - a + 1
            }
        }
        return out
    }

    fun cerrar(m: BooleanArray, w: Int, h: Int, r: Int) = pasada(pasada(m, w, h, r, true), w, h, r, false)
    fun abrir(m: BooleanArray, w: Int, h: Int, r: Int) = pasada(pasada(m, w, h, r, false), w, h, r, true)
}
