package es.tiro.puntuacion

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class ErrorApi(val codigo: Int, mensaje: String) : Exception(mensaje)

data class CompeticionRemota(
    val id: Int,
    val nombre: String,
    val fecha: String,
    val lugar: String,
    val entradasAbiertas: Int,
    val mia: Boolean,
    val ocupadaPor: String?,
)

data class ResultadoOp(val opId: String, val aceptada: Boolean, val motivo: String)

/** Cliente HTTP sencillo para el PC del campo. Llamar siempre fuera del hilo principal. */
class ApiCliente(
    private val url: String,
    private val clave: String,
    private val tabletId: String,
    private val tabletNombre: String,
) {
    private fun llamar(metodo: String, ruta: String, cuerpo: JSONObject? = null): String {
        val con = URL(url.trimEnd('/') + ruta).openConnection() as HttpURLConnection
        try {
            con.requestMethod = metodo
            con.connectTimeout = 3000
            con.readTimeout = 8000
            con.setRequestProperty("X-Clave", clave)
            con.setRequestProperty("X-Tablet", tabletId)
            con.setRequestProperty("X-Tablet-Nombre", tabletNombre)
            con.setRequestProperty("Accept", "application/json")
            if (cuerpo != null) {
                con.doOutput = true
                con.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                con.outputStream.use { it.write(cuerpo.toString().toByteArray(Charsets.UTF_8)) }
            }
            val codigo = con.responseCode
            val flujo = if (codigo in 200..299) con.inputStream else con.errorStream
            val texto = flujo?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (codigo !in 200..299) {
                val detalle = try { JSONObject(texto).optString("detail", texto) } catch (e: Exception) { texto }
                throw ErrorApi(codigo, detalle.ifBlank { "Error $codigo del PC" })
            }
            return texto
        } finally {
            con.disconnect()
        }
    }

    fun hola() { llamar("GET", "/api/hola") }

    /** Nombre del club y logo en base64 (o null). */
    fun club(): Pair<String, String?> {
        val o = JSONObject(llamar("GET", "/api/club"))
        return o.optString("nombre", "") to (if (o.isNull("logo")) null else o.optString("logo"))
    }

    fun competiciones(): List<CompeticionRemota> {
        val a = JSONArray(llamar("GET", "/api/competiciones"))
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            CompeticionRemota(
                id = o.getInt("id"), nombre = o.getString("nombre"), fecha = o.optString("fecha", ""),
                lugar = o.optString("lugar", ""), entradasAbiertas = o.optInt("entradas_abiertas"),
                mia = o.optBoolean("mia"),
                ocupadaPor = if (o.isNull("ocupada_por")) null else o.optString("ocupada_por"),
            )
        }
    }

    fun tomar(cid: Int) { llamar("POST", "/api/competiciones/$cid/tomar") }

    fun soltar(cid: Int) { llamar("POST", "/api/competiciones/$cid/soltar") }

    fun paquete(cid: Int): Paquete = Json.paquete(JSONObject(llamar("GET", "/api/competiciones/$cid/paquete")))

    fun enviar(ops: List<Operacion>): List<ResultadoOp> {
        val cuerpo = JSONObject().put("ops", JSONArray(ops.map { Json.operacion(it) }))
        val r = JSONObject(llamar("POST", "/api/disparos", cuerpo)).getJSONArray("resultados")
        return (0 until r.length()).map { i ->
            val o = r.getJSONObject(i)
            ResultadoOp(o.getString("op_id"), o.getString("estado") == "aceptada", o.optString("motivo", ""))
        }
    }
}
