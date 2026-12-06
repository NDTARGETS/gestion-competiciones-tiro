package es.tiro.puntuacion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeloTest {
    private val pistola = Modalidad(1, "PA10", "Pistola aire 10 m", 60, 10, false, 100, "diez", "10 int.")
    private val carabina = Modalidad(2, "CA10", "Carabina aire 10 m", 60, 10, true, 109, "ninguno", "")

    private fun paquete() = Paquete(
        7, "Tirada", "2026-12-13", mapOf(1 to pistola, 2 to carabina),
        listOf(Entrada(3, 1, "10:00", "en_curso", listOf(
            Puesto(1, 11, 1, "Senior", "", "Pérez, Luis", emptyMap()),
            Puesto(2, 12, 2, "Dama", "", "López, Ana", emptyMap()),
        ))),
    )

    @Test fun valoresValidos() {
        assertTrue(pistola.valorValido(100)); assertTrue(pistola.valorValido(0))
        assertFalse(pistola.valorValido(95)); assertFalse(pistola.valorValido(110))
        assertTrue(carabina.valorValido(109)); assertTrue(carabina.valorValido(0))
        assertFalse(carabina.valorValido(5)); assertFalse(carabina.valorValido(110))
    }

    @Test fun interiores() {
        assertTrue(pistola.interiorPermitido(100)); assertFalse(pistola.interiorPermitido(90))
        assertFalse(carabina.interiorPermitido(109))
    }

    @Test fun aplicarYBorrar() {
        var p = paquete()
        p = p.aplicar(Operacion("a", 11, 1, 100, true))
        p = p.aplicar(Operacion("b", 11, 2, 90, false))
        p = p.aplicar(Operacion("c", 11, 2, 80, false))
        val pu = p.puesto(11)!!
        assertEquals(180, pu.total)
        assertEquals(1, pu.interiores)
        assertEquals(180, pu.serie(0, 10))
        p = p.aplicar(Operacion("d", 11, 1, null, false))
        assertNull(p.puesto(11)!!.disparos[1])
        assertEquals(0, p.puesto(12)!!.disparos.size)
    }

    @Test fun formato() {
        assertEquals("10.4", formatear(104, true))
        assertEquals("9", formatear(90, false))
        assertEquals("0.0", formatear(0, true))
    }
}
