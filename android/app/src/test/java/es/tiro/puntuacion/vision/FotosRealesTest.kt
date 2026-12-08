package es.tiro.puntuacion.vision

import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.GZIPInputStream
import kotlin.math.hypot

/**
 * Fotos reales hechas con la tablet (blancos del club). Los agujeros sin tapar están anotados a mano;
 * los círculos negros grandes son parches y los números impresos no deben salir como impactos.
 */
class FotosRealesTest {
    private fun detectar(nombre: String, tipo: TipoBlanco): Deteccion {
        // Escala de grises en PGM comprimido (las pruebas de Android no tienen javax.imageio)
        val datos = GZIPInputStream(javaClass.getResourceAsStream("/blancos/$nombre")!!).readBytes()
        var pos = 0
        fun token(): String {
            while (datos[pos].toInt().toChar().isWhitespace()) pos++
            val ini = pos
            while (!datos[pos].toInt().toChar().isWhitespace()) pos++
            return String(datos, ini, pos - ini)
        }
        check(token() == "P5")
        val w = token().toInt(); val h = token().toInt(); token()
        pos++
        return Detector.detectar(Gris(w, h, datos.copyOfRange(pos, pos + w * h)), tipo, 5.6, 5)
    }

    private fun comprobar(d: Deteccion, agujeros: List<Pair<Int, Int>>, minimo: Int, maxFalsos: Int) {
        val hallados = agujeros.count { (x, y) -> d.impactos.any { hypot(it.x - x, it.y - y) < 12 } }
        val falsos = d.impactos.count { i -> agujeros.none { (x, y) -> hypot(i.x - x, i.y - y) < 12 } }
        assertTrue("Encontrados $hallados de ${agujeros.size}: ${d.impactos}", hallados >= minimo)
        assertTrue("Falsos $falsos: ${d.impactos}", falsos <= maxFalsos)
    }

    @Test fun precision() {
        val agujeros = listOf(
            773 to 1306, 972 to 1283, 940 to 1454, 811 to 1472, 840 to 1507, 737 to 1529,
            708 to 1479, 974 to 1483, 908 to 1571, 770 to 1620, 958 to 1350, 910 to 1237,
        )
        comprobar(detectar("precision-1.pgm.gz", TipoBlanco.PRECISION), agujeros, minimo = 9, maxFalsos = 1)
    }

    @Test fun velocidad() {
        val agujeros = listOf(
            962 to 1095, 843 to 1365, 933 to 1396, 1071 to 1384, 666 to 1445, 866 to 1444,
            846 to 1503, 804 to 1520, 960 to 1504, 743 to 1616, 901 to 1637, 762 to 1693, 760 to 1732,
        )
        comprobar(detectar("velocidad-1.pgm.gz", TipoBlanco.VELOCIDAD), agujeros, minimo = 11, maxFalsos = 1)
    }
}
