package es.tiro.puntuacion

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Guarda todo el estado de la tablet en un fichero. Se escribe de forma
 * atómica tras cada anotación, así que aunque se cierre la app o se acabe
 * la batería no se pierde lo puntuado.
 */
class Almacen(context: Context) {
    private val fichero = AtomicFile(File(context.filesDir, "estado.json"))

    fun cargar(): Estado = try {
        Json.estado(JSONObject(String(fichero.readFully(), Charsets.UTF_8)))
    } catch (e: Exception) {
        Estado(tabletId = UUID.randomUUID().toString())
    }

    fun guardar(estado: Estado) {
        val salida = fichero.startWrite()
        try {
            salida.write(Json.estado(estado).toString().toByteArray(Charsets.UTF_8))
            fichero.finishWrite(salida)
        } catch (e: Exception) {
            fichero.failWrite(salida)
            throw e
        }
    }
}
