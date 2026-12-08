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

    /** Solo para pruebas: recibe las máscaras intermedias. */
    internal var depurar: ((nombre: String, m: BooleanArray, w: Int, h: Int) -> Unit)? = null
    internal var traza: ((String) -> Unit)? = null
    internal var depurarPuntos: ((List<Triple<Double, Double, Double>>) -> Unit)? = null

    /** Resultado de mirar un fotograma de la cámara antes de hacer la foto. */
    data class Encuadre(
        val listo: Boolean,
        val mensaje: String,
        /** Centro y radio del negro en fracciones del lado menor del fotograma (para estabilidad). */
        val cx: Double = 0.0, val cy: Double = 0.0, val radio: Double = 0.0,
        /** Nitidez del borde del negro (más alto = más enfocado). */
        val nitidez: Double = 0.0,
    )

    /**
     * Comprueba en un fotograma de vista previa que el blanco está dentro de la guía:
     * el negro centrado, del tamaño que marca la guía (cartón de 550 mm ocupando el 86 % del lado
     * menor) y de frente. Es rápido: trabaja con una imagen de unos 360 px.
     */
    fun comprobarEncuadre(img: Gris, tipo: TipoBlanco): Encuadre {
        val f = max(1, max(img.ancho, img.alto) / 360)
        val p = img.reducir(f)
        val e = buscarNegro(p, null) ?: return Encuadre(false, "Buscando el blanco…")
        val lado = min(p.ancho, p.alto).toDouble()
        val esperado = lado * 0.43 * tipo.radioNegroMm / 275.0
        val r = sqrt(e.a * e.b)
        val dx = (e.cx - p.ancho / 2.0) / lado
        val dy = (e.cy - p.alto / 2.0) / lado
        val nit = nitidezBorde(img, e.escalar(f.toDouble(), 0.0, 0.0))
        val base = Encuadre(false, "", e.cx / lado, e.cy / lado, r / lado, nit)
        return when {
            r < esperado * 0.85 -> base.copy(mensaje = "Acércate un poco")
            r > esperado * 1.12 -> base.copy(mensaje = "Aléjate un poco")
            hypot(dx, dy) > 0.05 -> base.copy(mensaje = "Centra el negro en el círculo")
            e.b / e.a < 0.9 -> base.copy(mensaje = "Ponte más de frente al blanco")
            else -> base.copy(listo = true, mensaje = "Bien encuadrado. No te muevas…")
        }
    }

    /** Diferencia media de gris a ambos lados del borde del negro: baja si la imagen está movida o desenfocada. */
    private fun nitidezBorde(img: Gris, e: Elipse): Double {
        var suma = 0.0
        var n = 0
        val paso = max(1.0, e.a * 0.015)
        for (k in 0 until 48) {
            val th = k * 2 * PI / 48
            val ct = kotlin.math.cos(th); val st = kotlin.math.sin(th)
            fun gris(esc: Double): Int? {
                val (x, y) = e.aPx(esc * ct, esc * st, 1.0)
                val xi = x.toInt(); val yi = y.toInt()
                return if (xi in 0 until img.ancho && yi in 0 until img.alto) img.at(xi, yi) else null
            }
            val dentro = gris(1.0 - paso / e.a) ?: continue
            val fuera = gris(1.0 + paso / e.a) ?: continue
            suma += fuera - dentro
            n++
        }
        return if (n == 0) 0.0 else suma / n
    }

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
        val eNegro = buscarNegro(rec, centroRec) ?: return sinBlanco
        // Afinar centro y escala con las líneas de los anillos (más preciso que el borde del negro)
        // Dos pasadas: la segunda busca las líneas alrededor de la elipse ya corregida
        var ajuste = refinarConAnillos(rec, eNegro, tipo)
        ajuste?.let { primero -> refinarConAnillos(rec, primero.first, tipo)?.let { ajuste = it } }
        val eRec = ajuste?.first ?: eNegro
        val anillosMedidos = ajuste?.second.orEmpty().map { (r, ox, oy, coef) ->
            // de píxeles del recorte a píxeles de la foto: x_rec = (x - x0)/g - 0.5
            val gg = g.toDouble()
            val a = coef[0] / (gg * gg); val b = coef[1] / (gg * gg); val c = coef[2] / (gg * gg)
            AnilloMedido(r, x0 + (ox + 0.5) * gg, y0 + (oy + 0.5) * gg,
                listOf(a, b, c, coef[3] / gg, coef[4] / gg, coef[5]))
        }
        val elipse = eRec.escalar(g.toDouble(), x0.toDouble(), y0.toDouble())
        if (eRec.b / eRec.a < 0.8) avisos += "La foto está muy inclinada: hazla más de frente."
        val bordes = listOf(1.0 to 0.0, -1.0 to 0.0, 0.0 to 1.0, 0.0 to -1.0).map { (du, dv) ->
            elipse.aPx(du * tipo.radioPuntuableMm, dv * tipo.radioPuntuableMm, tipo.radioNegroMm)
        }
        if (bordes.any { (bx, by) -> bx < 0 || by < 0 || bx >= foto.ancho || by >= foto.alto })
            avisos += "Parte del blanco queda fuera de la foto."

        /** Distancia al centro (mm) de un punto del recorte. */
        val radioRec = { x: Double, y: Double -> distanciaMm(x0 + (x + 0.5) * g, y0 + (y + 0.5) * g, elipse, tipo, anillosMedidos) }

        // 3. Puntos anómalos
        val pxmmRec = eRec.pxPorMm(tipo.radioNegroMm)
        val agujeroPx = calibreMm * 0.9 * pxmmRec
        val an = anomalias(rec, eRec, tipo, calibreMm)
        val contraste = an.contraste
        if (contraste < 40) avisos += "Hay poco contraste. Mejora la luz o evita reflejos."

        // 4. Limpieza
        val w = rec.ancho
        val h = rec.alto
        val areaAgujero = PI * (agujeroPx / 2) * (agujeroPx / 2)
        // Núcleo oscuro (se ve el fondo por el agujero), sin los bordes finos que deja la cámara
        // junto a las líneas y números blancos
        val nucleo = Morfo.abrir(an.nucleo, w, h, 1)
        // Parches negros (tapan agujeros de series anteriores): manchas negras grandes. Se ignoran.
        val parche = BooleanArray(w * h)
        for (c in Morfo.componentes(nucleo, w, h)) {
            if (c.area > areaAgujero * 2.5) c.pixeles?.forEach { parche[it] = true }
        }
        val parcheAmpliado = Morfo.dilatar(parche, w, h, max(1, (1.0 * pxmmRec).roundToInt()))
        depurar?.invoke("1-anomalos", an.anomalo, w, h)
        depurar?.invoke("2-nucleo", nucleo, w, h)
        depurar?.invoke("2b-parches", parcheAmpliado, w, h)

        data class Candidato(val cx: Double, val cy: Double, val n: Int, val dudoso: Boolean)
        val candidatos = mutableListOf<Candidato>()

        // 5a. Dentro del negro: el agujero es un anillo claro (papel roto) con el centro más oscuro
        // que la tinta (se ve el fondo). Se busca con un filtro "anillo menos centro".
        for ((x, y, doble) in agujerosEnNegro(rec, an, parcheAmpliado, eRec, tipo, calibreMm, pxmmRec, radioRec)) {
            candidatos += Candidato(x, y, if (doble) 2 else 1, doble)
        }

        // 5b. En la zona blanca: manchas oscuras del tamaño del agujero
        var m = BooleanArray(w * h) { !an.zonaNegra[it] && an.anomalo[it] && !parcheAmpliado[it] }
        m = Morfo.cerrar(m, w, h, max(1, (agujeroPx * 0.12).roundToInt()))
        m = Morfo.abrir(m, w, h, max(1, (agujeroPx * 0.22).roundToInt()))
        depurar?.invoke("3-limpio", m, w, h)
        for (c in Morfo.componentes(m, w, h)) {
            val area = c.area.toDouble()
            if (area < areaAgujero * 0.35) continue
            if (area > areaAgujero * 9) continue // sombra, pegatina o similar
            val elong = c.elongacion()
            if (elong > 3.5 && area > areaAgujero * 2.5) continue
            if (enNumero(c.cx, c.cy, eRec, tipo, pxmmRec, radioRec) && area < areaAgujero * 0.8) continue
            val n = (area / (areaAgujero * 0.95)).roundToInt().coerceIn(1, 5)
            val centros = if (n == 1) listOf(c.cx to c.cy) else c.dividir(n)
            // Un agujero en el borde del negro ya puede estar contado por su parte negra
            for ((x, y) in centros) {
                if (candidatos.any { hypot(it.cx - x, it.cy - y) < agujeroPx * 0.8 }) continue
                candidatos += Candidato(x, y, n, n > 1 || (n == 1 && elong > 1.8))
            }
        }

        // 6. Puntuación
        val impactos = mutableListOf<Impacto>()
        for (cand in candidatos) {
            val fx = x0 + (cand.cx + 0.5) * g
            val fy = y0 + (cand.cy + 0.5) * g
            val d = distanciaMm(fx, fy, elipse, tipo, anillosMedidos)
            if (d > tipo.radioPuntuableMm + calibreMm + 15) continue
            impactos += Impacto(
                fx, fy, d, tipo.valor(d, calibreMm), tipo.interior(d, calibreMm),
                dudoso = cand.dudoso || tipo.cercaDeLinea(d, calibreMm),
            )
        }
        impactos.sortWith(compareByDescending<Impacto> { it.valor }.thenBy { it.distanciaMm })
        when {
            impactos.size < disparosEsperados -> avisos +=
                "He encontrado ${impactos.size} de $disparosEsperados impactos. Si falta alguno, tócalo en la foto; si fue fuera, se anotará 0."
            impactos.size > disparosEsperados -> avisos +=
                "He encontrado ${impactos.size} impactos y la serie es de $disparosEsperados. Quita los que sobren tocándolos."
        }
        return Deteccion(tipo, calibreMm, elipse, impactos, avisos, anillosMedidos)
    }

    /**
     * ¿Está el punto sobre uno de los números impresos? Van en los ejes (blanco derecho en la foto),
     * en medio de cada anillo: precisión del 1 al 9 en los cuatro ejes; velocidad del 5 al 9 en el vertical.
     */
    private fun enNumero(x: Double, y: Double, e: Elipse, tipo: TipoBlanco, pxmm: Double, radio: (Double, Double) -> Double): Boolean {
        val lateralX = kotlin.math.abs(x - e.cx) / pxmm  // distancia al eje vertical
        val lateralY = kotlin.math.abs(y - e.cy) / pxmm  // distancia al eje horizontal
        val lateral = if (tipo == TipoBlanco.PRECISION) min(lateralX, lateralY) else lateralX
        val medio = if (tipo == TipoBlanco.PRECISION) 6.5 else 6.0
        if (lateral > medio) return false
        val r = radio(x, y)
        val centros = tipo.anillos.zipWithNext { a, b -> (a.second + b.second) / 2 } +
            (tipo.anillos.last().second - if (tipo == TipoBlanco.PRECISION) 12.5 else 20.0)
        return centros.any { kotlin.math.abs(r - it) < medio }
    }

    /**
     * Agujeros dentro del negro. En la foto se ven como un anillo claro (el papel roto), a veces
     * incompleto, del tamaño del calibre, con el centro oscuro. Se buscan las manchas claras de ese
     * tamaño que no son líneas de anillo ni números, y se ajusta un círculo para hallar el centro.
     */
    private fun agujerosEnNegro(
        img: Gris, an: Anomalias, parche: BooleanArray, e: Elipse, tipo: TipoBlanco,
        calibreMm: Double, pxmm: Double, radio: (Double, Double) -> Double,
    ): List<Triple<Double, Double, Boolean>> {
        val w = img.ancho
        val h = img.alto
        val rn = tipo.radioNegroMm
        val calPx = calibreMm * pxmm
        val margen = calibreMm * 0.3
        var m = BooleanArray(w * h) { i ->
            an.anomalo[i] && an.zonaNegra[i] && !parche[i] && run {
                val (u, v) = e.aMm((i % w).toDouble(), (i / w).toDouble(), rn)
                hypot(u, v) < rn - margen
            }
        }
        m = Morfo.cerrar(m, w, h, 1)
        val areaDisco = PI * (calPx * 0.45) * (calPx * 0.45)
        val res = ArrayList<Triple<Double, Double, Boolean>>()
        for (c in Morfo.componentes(m, w, h)) {
            val tam = max(c.x1 - c.x0 + 1, c.y1 - c.y0 + 1).toDouble()
            if (c.area < areaDisco * 0.06) continue
            if (tam < calPx * 0.35 || tam > calPx * 2.6) continue
            if (c.area > areaDisco * 2.2) continue
            if (enNumero(c.cx, c.cy, e, tipo, pxmm, radio)) continue
            val px = c.pixeles ?: continue
            if (tam <= calPx * 1.5) {
                if (c.elongacion() > 3.2) continue // trozo de línea de anillo
                val (x, y) = centroCirculo(px, w, calPx / 2) ?: (c.cx to c.cy)
                res += Triple(x, y, false)
            } else {
                if (c.elongacion() > 4) continue // trozo de línea
                res += c.dividir(2).map { Triple(it.first, it.second, true) }
            }
        }
        // Trozos del mismo anillo: se juntan
        val unidos = ArrayList<Triple<Double, Double, Boolean>>()
        for (p in res) {
            val k = unidos.indexOfFirst { !it.third && !p.third && hypot(it.first - p.first, it.second - p.second) < calPx * 0.8 }
            if (k < 0) unidos += p
            else unidos[k] = Triple((unidos[k].first + p.first) / 2, (unidos[k].second + p.second) / 2, false)
        }
        return unidos
    }

    /** Centro del círculo que mejor pasa por los píxeles (ajuste de Kåsa); null si no parece un agujero. */
    private fun centroCirculo(px: IntArray, w: Int, radioEsperado: Double): Pair<Double, Double>? {
        if (px.size < 8) return null
        var mx = 0.0; var my = 0.0
        for (p in px) { mx += p % w; my += p / w }
        mx /= px.size; my /= px.size
        var suu = 0.0; var svv = 0.0; var suv = 0.0; var suuu = 0.0; var svvv = 0.0; var suvv = 0.0; var svuu = 0.0
        for (p in px) {
            val u = p % w - mx; val v = p / w - my
            suu += u * u; svv += v * v; suv += u * v
            suuu += u * u * u; svvv += v * v * v; suvv += u * v * v; svuu += v * u * u
        }
        val det = suu * svv - suv * suv
        if (kotlin.math.abs(det) < 1e-9) return null
        val b1 = 0.5 * (suuu + suvv)
        val b2 = 0.5 * (svvv + svuu)
        val uc = (b1 * svv - b2 * suv) / det
        val vc = (suu * b2 - suv * b1) / det
        val r = sqrt(uc * uc + vc * vc + (suu + svv) / px.size)
        if (r < radioEsperado * 0.5 || r > radioEsperado * 1.6) return null
        return (mx + uc) to (my + vc)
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
            // Puede rozar el borde de la foto (el negro del blanco de velocidad es casi todo el cartón)
            val enBorde = c.pixeles?.count { val x = it % w; val y = it / w; x == 0 || y == 0 || x == w - 1 || y == h - 1 } ?: 0
            if (enBorde > sqrt(c.area.toDouble()) * 0.35) continue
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
    private class Anomalias(
        /** No encaja con el blanco esperado. */
        val anomalo: BooleanArray,
        /** Claro dentro del negro, incluidas las líneas blancas de los anillos. */
        val claro: BooleanArray,
        val negroLocal: IntArray,
        val blancoLocal: IntArray,
        /** Más oscuro que la tinta negra: se ve el fondo a través del agujero. */
        val nucleo: BooleanArray,
        val zonaNegra: BooleanArray,
        val contraste: Int,
    )

    private fun anomalias(img: Gris, e: Elipse, tipo: TipoBlanco, calibreMm: Double): Anomalias {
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
        val lineasNegro = (tipo.anillos.map { it.second } + tipo.radioInteriorMm).filter { it < rNegro - 1 }
        val rMax = tipo.radioPuntuableMm + calibreMm + 15
        val out = BooleanArray(w * h)
        val zonaNegra = BooleanArray(w * h)
        val nucleo = BooleanArray(w * h)
        val claro = BooleanArray(w * h)
        val negroLocal = IntArray(w * h)
        val blancoLocal = IntArray(w * h)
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
            val i = y * w + x
            negroLocal[i] = n
            blancoLocal[i] = b
            if (r < rNegro) {
                nucleo[i] = g < min(n * 0.5, n - 10.0)
                // Las líneas blancas de los anillos dentro del negro no cuentan
                val enLinea = lineasNegro.any { kotlin.math.abs(r - it) < 1.2 }
                claro[i] = g > n + c * 0.3
                out[i] = claro[i] && !enLinea
            } else {
                out[i] = g < b - c * 0.45
                nucleo[i] = out[i]
            }
        }
        return Anomalias(out, claro, negroLocal, blancoLocal, nucleo, zonaNegra, blancoGlobal - negroGlobal)
    }

    /**
     * Busca las líneas blancas de los anillos dentro del negro (radios conocidos) y ajusta a todas
     * a la vez una familia de elipses concéntricas: (p - c)ᵀ M (p - c) = R².
     */
    internal fun refinarConAnillos(img: Gris, e: Elipse, tipo: TipoBlanco):
        Pair<Elipse, List<Cuadrupla>>? {
        val rn = tipo.radioNegroMm
        val radios = (tipo.anillos.map { it.second } + tipo.radioInteriorMm).filter { it < rn - 3 }
        if (radios.size < 2) return null
        fun muestra(x: Double, y: Double): Double {
            val xi = x.toInt(); val yi = y.toInt()
            if (xi < 0 || yi < 0 || xi >= img.ancho - 1 || yi >= img.alto - 1) return -1.0
            val fx = x - xi; val fy = y - yi
            return img.at(xi, yi) * (1 - fx) * (1 - fy) + img.at(xi + 1, yi) * fx * (1 - fy) +
                img.at(xi, yi + 1) * (1 - fx) * fy + img.at(xi + 1, yi + 1) * fx * fy
        }
        data class Punto(val x: Double, val y: Double, val r: Double)
        var puntos = mutableListOf<Punto>()
        val busqueda = 4.0
        val medioGrosor = if (tipo == TipoBlanco.VELOCIDAD) 0.37 else 0.17
        for (paso in 0 until 120) {
            val th = paso * 2 * PI / 120
            val ct = kotlin.math.cos(th); val st = kotlin.math.sin(th)
            for (r in radios) {
                var mejor = -1.0; var sMejor = 0.0; var minimo = 999.0
                var s = r - busqueda
                while (s <= r + busqueda) {
                    val (px, py) = e.aPx(s * ct, s * st, rn)
                    val v = muestra(px, py)
                    if (v < 0) { mejor = -1.0; break }
                    if (v > mejor) { mejor = v; sMejor = s }
                    if (v < minimo) minimo = v
                    s += 0.2
                }
                if (mejor < 0 || mejor - minimo < 30) continue
                val (px, py) = e.aPx(sMejor * ct, sMejor * st, rn)
                // El centro de la línea está medio grosor por dentro del radio reglamentario
                puntos += Punto(px - e.cx, py - e.cy, r - medioGrosor)
            }
        }
        var res: DoubleArray? = null
        repeat(3) {
            if (puntos.size < 20) { traza?.invoke("refinar: pocos puntos ${puntos.size}"); return null }
            val sol = ajustarConicas(puntos.map { Triple(it.x, it.y, it.r) }) ?: return null
            res = sol
            // Quitar puntos que no encajan (impactos, números, parches)
            val err = puntos.map { p -> kotlin.math.abs(radioConica(sol, p.x, p.y) - p.r) }
            val med = err.sorted()[err.size / 2]
            val limite = max(0.6, med * 3)
            puntos = puntos.filterIndexed { i, _ -> err[i] <= limite }.toMutableList()
        }
        val sol = res ?: return null
        depurarPuntos?.invoke(puntos.map { Triple(it.x + e.cx, it.y + e.cy, it.r) })
        // Además, cada anillo por separado (para corregir perspectiva y papel doblado)
        val porAnillo = ArrayList<Cuadrupla>()
        for (r in radios) {
            val rLinea = r - medioGrosor
            var pr = puntos.filter { it.r == rLinea }
            var solR: DoubleArray? = null
            for (vuelta in 0 until 2) {
                if (pr.size < 15) { solR = null; break }
                val sR = ajustarAnillo(pr.map { it.x to it.y }, rLinea) ?: break
                solR = sR
                val err = pr.map { p -> kotlin.math.abs(radioConica(sR, p.x, p.y) - p.r) }
                val med = err.sorted()[err.size / 2]
                pr = pr.filterIndexed { i, _ -> err[i] <= max(0.4, med * 3) }
            }
            val sR = solR ?: continue
            if (sR[0] <= 0 || sR[0] * sR[2] - sR[1] * sR[1] <= 0) continue
            porAnillo += Cuadrupla(rLinea, e.cx, e.cy, sR.toList())
        }
        val (a, b, c, qx, qy) = sol
        val det = a * c - b * b
        if (a <= 0 || det <= 0) return null
        val cx = (c * qx - b * qy) / det
        val cy = (a * qy - b * qx) / det
        val m = (a + c) / 2
        val d = sqrt(((a - c) / 2) * ((a - c) / 2) + b * b)
        val lMax = m + d
        val lMin = m - d
        if (lMin <= 0) return null
        // Eje mayor: dirección del autovalor pequeño
        val ang = 0.5 * atan2(2 * b, a - c) + PI / 2
        val nueva = Elipse(e.cx + cx, e.cy + cy, rn / sqrt(lMin), rn / sqrt(lMax), ang)
        traza?.invoke("refinar: puntos=${puntos.size} antes=$e despues=$nueva")
        // Sensatez: no muy lejos de lo medido con el borde del negro
        val pxmm = e.pxPorMm(rn)
        if (hypot(cx, cy) > 6 * pxmm) return null
        if (kotlin.math.abs(nueva.pxPorMm(rn) / pxmm - 1) > 0.06) return null
        // Cada anillo debe estar centrado cerca del ajuste conjunto
        val buenos = porAnillo.filter { q ->
            val s6 = q.coef
            val dd = s6[0] * s6[2] - s6[1] * s6[1]
            val ccx = (s6[2] * s6[3] - s6[1] * s6[4]) / dd
            val ccy = (s6[0] * s6[4] - s6[1] * s6[3]) / dd
            hypot(ccx - cx, ccy - cy) < 4 * pxmm
        }
        return nueva to buenos
    }

    internal data class Cuadrupla(val radioMm: Double, val ox: Double, val oy: Double, val coef: List<Double>)

    /**
     * Elipse de un solo anillo: a·x² + 2b·xy + c·y² − 2qx·x − 2qy·y = 1. Se devuelve escalada para
     * que el valor en un punto sea su radio² en mm (formato [a, b, c, qx, qy, k]).
     */
    private fun ajustarAnillo(p: List<Pair<Double, Double>>, radioMm: Double): DoubleArray? {
        val n = 5
        val ata = Array(n) { DoubleArray(n) }
        val atb = DoubleArray(n)
        for ((x, y) in p) {
            val f = doubleArrayOf(x * x, 2 * x * y, y * y, -2 * x, -2 * y)
            for (i in 0 until n) {
                atb[i] += f[i]
                for (j in 0 until n) ata[i][j] += f[i] * f[j]
            }
        }
        val s = resolver(ata, atb) ?: return null
        val (a, b, c, qx, qy) = s
        val det = a * c - b * b
        if (a <= 0 || det <= 0) return null
        val cx = (c * qx - b * qy) / det
        val cy = (a * qy - b * qx) / det
        val cmc = a * cx * cx + 2 * b * cx * cy + c * cy * cy
        val esc = 1 + cmc
        if (esc <= 0) return null
        val f = radioMm * radioMm / esc
        return doubleArrayOf(a * f, b * f, c * f, qx * f, qy * f, cmc * f)
    }

    private fun resolver(ata: Array<DoubleArray>, atb: DoubleArray): DoubleArray? {
        val n = atb.size
        for (col in 0 until n) {
            var piv = col
            for (r in col + 1 until n) if (kotlin.math.abs(ata[r][col]) > kotlin.math.abs(ata[piv][col])) piv = r
            if (kotlin.math.abs(ata[piv][col]) < 1e-18) return null
            val t = ata[col]; ata[col] = ata[piv]; ata[piv] = t
            val tb = atb[col]; atb[col] = atb[piv]; atb[piv] = tb
            for (r in 0 until n) if (r != col) {
                val fct = ata[r][col] / ata[col][col]
                for (k in col until n) ata[r][k] -= fct * ata[col][k]
                atb[r] -= fct * atb[col]
            }
        }
        return DoubleArray(n) { atb[it] / ata[it][it] }
    }

    /** Radio (mm) que corresponde al punto según la solución [a, b, c, qx, qy, k]. */
    private fun radioConica(s: DoubleArray, x: Double, y: Double): Double {
        val v = s[0] * x * x + 2 * s[1] * x * y + s[2] * y * y - 2 * s[3] * x - 2 * s[4] * y + s[5]
        return sqrt(max(0.0, v))
    }

    /** Mínimos cuadrados de a·x² + 2b·xy + c·y² − 2qx·x − 2qy·y + k = R². */
    private fun ajustarConicas(p: List<Triple<Double, Double, Double>>): DoubleArray? {
        val n = 6
        val ata = Array(n) { DoubleArray(n) }
        val atb = DoubleArray(n)
        for ((x, y, r) in p) {
            val f = doubleArrayOf(x * x, 2 * x * y, y * y, -2 * x, -2 * y, 1.0)
            for (i in 0 until n) {
                atb[i] += f[i] * r * r
                for (j in 0 until n) ata[i][j] += f[i] * f[j]
            }
        }
        // Gauss con pivote
        for (col in 0 until n) {
            var piv = col
            for (r in col + 1 until n) if (kotlin.math.abs(ata[r][col]) > kotlin.math.abs(ata[piv][col])) piv = r
            if (kotlin.math.abs(ata[piv][col]) < 1e-12) return null
            val t = ata[col]; ata[col] = ata[piv]; ata[piv] = t
            val tb = atb[col]; atb[col] = atb[piv]; atb[piv] = tb
            for (r in 0 until n) if (r != col) {
                val f = ata[r][col] / ata[col][col]
                for (k in col until n) ata[r][k] -= f * ata[col][k]
                atb[r] -= f * atb[col]
            }
        }
        return DoubleArray(n) { atb[it] / ata[it][it] }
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
    fun rellenarHuecos(m: BooleanArray, w: Int, h: Int, maxArea: Int, condicion: (IntArray) -> Boolean = { true }): BooleanArray {
        val inv = BooleanArray(m.size) { !m[it] }
        val out = m.copyOf()
        for (c in componentes(inv, w, h)) {
            if (c.x0 == 0 || c.y0 == 0 || c.x1 == w - 1 || c.y1 == h - 1) continue
            if (c.area > maxArea) continue
            val px = c.pixeles ?: continue
            if (!condicion(px)) continue
            px.forEach { out[it] = true }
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

    fun dilatar(m: BooleanArray, w: Int, h: Int, r: Int) = pasada(m, w, h, r, true)
    fun cerrar(m: BooleanArray, w: Int, h: Int, r: Int) = pasada(pasada(m, w, h, r, true), w, h, r, false)
    fun abrir(m: BooleanArray, w: Int, h: Int, r: Int) = pasada(pasada(m, w, h, r, false), w, h, r, true)
}
