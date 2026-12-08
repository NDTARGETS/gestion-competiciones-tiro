package es.tiro.puntuacion

import es.tiro.puntuacion.vision.AnilloMedido
import es.tiro.puntuacion.vision.Deteccion
import es.tiro.puntuacion.vision.Elipse
import es.tiro.puntuacion.vision.Impacto
import es.tiro.puntuacion.vision.TipoBlanco
import org.junit.Assert.assertEquals
import org.junit.Test

class FotosTest {
    @Test fun jsonIdaYVuelta() {
        val d = Deteccion(TipoBlanco.VELOCIDAD, 9.1, Elipse(10.0, 20.0, 300.0, 290.0, 0.1),
            listOf(Impacto(1.0, 2.0, 3.0, 9, false, true), Impacto(4.0, 5.0, 6.0, 10, true, false, manual = true)),
            listOf("aviso"), listOf(AnilloMedido(49.6, 1.0, 2.0, listOf(1.0, 0.1, 1.1, 2.0, 3.0, 4.0))))
        assertEquals(d, Fotos.deJson(Fotos.aJson(d)))
    }
}
