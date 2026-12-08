package es.tiro.puntuacion.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class DetectorTest {
    private fun valoresEsperados(tipo: TipoBlanco, imp: List<Pair<Double, Double>>, cal: Double = 5.6) =
        imp.map { tipo.valor(hypot(it.first, it.second), cal) }.sortedDescending()

    private fun comprobar(tipo: TipoBlanco, imp: List<Pair<Double, Double>>, foto: Gris, cal: Double = 5.6) {
        val d = Detector.detectar(foto, tipo, cal, imp.size)
        assertNotNull("No encuentra el blanco: ${d.avisos}", d.elipse)
        assertEquals("Avisos: ${d.avisos}", valoresEsperados(tipo, imp, cal), d.impactos.map { it.valor })
    }

    @Test fun reglasDePuntuacion() {
        val p = TipoBlanco.PRECISION
        assertEquals(10, p.valor(0.0, 5.6))
        assertEquals(10, p.valor(27.7, 5.6))   // el borde del agujero toca la línea del 10
        assertEquals(9, p.valor(27.9, 5.6))
        assertEquals(1, p.valor(252.0, 5.6))
        assertEquals(0, p.valor(253.0, 5.6))
        assertTrue(p.interior(15.0, 5.6))
        val v = TipoBlanco.VELOCIDAD
        assertEquals(10, v.valor(52.0, 5.6))
        assertEquals(5, v.valor(250.0, 5.6))
        assertEquals(0, v.valor(254.0, 5.6))
    }

    @Test fun blancosPorSerie() {
        assertEquals(TipoBlanco.PRECISION, blancoDeSerie("P25", 5))
        assertEquals(TipoBlanco.VELOCIDAD, blancoDeSerie("P25", 6))
        assertEquals(TipoBlanco.VELOCIDAD, blancoDeSerie("PV25", 0))
        assertEquals(TipoBlanco.PRECISION, blancoDeSerie("PE25", 11))
        assertEquals(null, blancoDeSerie("PA10", 0))
    }

    private val serieP = listOf(3.0 to 4.0, -30.0 to 12.0, 20.0 to -60.0, 80.0 to 40.0, -140.0 to -100.0)

    @Test fun precisionDeFrente() {
        comprobar(TipoBlanco.PRECISION, serieP, Sintetico.foto(TipoBlanco.PRECISION, serieP))
    }

    @Test fun precisionInclinadaYConLuzDesigual() {
        val f = Sintetico.foto(TipoBlanco.PRECISION, serieP, aplastado = 0.88, angulo = 0.06,
            centro = 1150.0 to 1250.0, luz = 0.45, ruido = 10.0, semilla = 3)
        comprobar(TipoBlanco.PRECISION, serieP, f)
    }

    @Test fun precisionConFotoPequena() {
        val f = Sintetico.foto(TipoBlanco.PRECISION, serieP, ancho = 1500, alto = 1500, pxPorMm = 2.3)
        comprobar(TipoBlanco.PRECISION, serieP, f)
    }

    @Test fun velocidad() {
        val imp = listOf(10.0 to -5.0, 60.0 to 20.0, -100.0 to 30.0, 20.0 to -150.0, -180.0 to -120.0)
        val f = Sintetico.foto(TipoBlanco.VELOCIDAD, imp, semilla = 5)
        comprobar(TipoBlanco.VELOCIDAD, imp, f)
    }

    @Test fun fuegoCentral38() {
        val imp = listOf(5.0 to 5.0, -40.0 to 20.0, 15.0 to 90.0, 110.0 to -60.0, -20.0 to -175.0)
        val f = Sintetico.foto(TipoBlanco.PRECISION, imp, calibreMm = 9.1, semilla = 9)
        comprobar(TipoBlanco.PRECISION, imp, f, cal = 9.1)
    }

    @Test fun calibres() {
        assertEquals(listOf(CAL_22), calibresDe("PE25"))
        assertEquals(".32", calibresDe("PFC25").first().nombre)
        assertEquals("9 mm", calibresDe("P9MM").first().nombre)
    }

    @Test fun impactosSuperpuestos() {
        val imp = listOf(0.0 to 0.0, 4.0 to 1.0, -70.0 to 15.0, 40.0 to 110.0, 120.0 to -120.0)
        val f = Sintetico.foto(TipoBlanco.PRECISION, imp, semilla = 7)
        val d = Detector.detectar(f, TipoBlanco.PRECISION, 5.6, 5)
        assertEquals(d.avisos.toString(), 5, d.impactos.size)
        assertTrue(d.impactos.any { it.dudoso })
    }

    @Test fun fueraDelPapelNoHayBlanco() {
        val f = Gris(800, 600, ByteArray(800 * 600) { 120 })
        val d = Detector.detectar(f, TipoBlanco.PRECISION, 5.6)
        assertEquals(null, d.elipse)
        assertTrue(d.avisos.isNotEmpty())
    }

    @Test fun encuadreParaAutocaptura() {
        // Fotograma de vista previa 640x480 con el cartón (550 mm) ocupando el 86 % del alto
        val px = 480 * 0.86 / 550
        val bien = Sintetico.foto(TipoBlanco.PRECISION, serieP, ancho = 640, alto = 480, pxPorMm = px)
        val e = Detector.comprobarEncuadre(bien, TipoBlanco.PRECISION)
        assertTrue(e.mensaje, e.listo)
        val lejos = Sintetico.foto(TipoBlanco.PRECISION, serieP, ancho = 640, alto = 480, pxPorMm = px * 0.7)
        assertEquals("Acércate un poco", Detector.comprobarEncuadre(lejos, TipoBlanco.PRECISION).mensaje)
        val ladeado = Sintetico.foto(TipoBlanco.PRECISION, serieP, ancho = 640, alto = 480, pxPorMm = px, centro = 380.0 to 240.0)
        assertEquals("Centra el negro en el círculo", Detector.comprobarEncuadre(ladeado, TipoBlanco.PRECISION).mensaje)
        val vel = Sintetico.foto(TipoBlanco.VELOCIDAD, emptyList(), ancho = 640, alto = 480, pxPorMm = px)
        assertTrue(Detector.comprobarEncuadre(vel, TipoBlanco.VELOCIDAD).listo)
    }

    @Test fun impactoManual() {
        val serie = listOf(0.0 to 0.0)
        val f = Sintetico.foto(TipoBlanco.PRECISION, serie, ancho = 1600, alto = 1600, pxPorMm = 2.5)
        val d = Detector.detectar(f, TipoBlanco.PRECISION, 5.6, 1)
        val e = d.elipse!!
        val (x, y) = e.aPx(0.0, 120.0, TipoBlanco.PRECISION.radioNegroMm)
        val m = d.impactoEn(x, y)!!
        assertEquals(6, m.valor)
    }
}
