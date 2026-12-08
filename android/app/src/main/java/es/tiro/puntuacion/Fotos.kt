package es.tiro.puntuacion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Environment
import es.tiro.puntuacion.vision.AnilloMedido
import es.tiro.puntuacion.vision.Deteccion
import es.tiro.puntuacion.vision.Elipse
import es.tiro.puntuacion.vision.Impacto
import es.tiro.puntuacion.vision.TipoBlanco
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Fotos de las series, guardadas en la memoria de la tablet:
 * Android/data/es.tiro.puntuacion/files/Pictures/fotos/competicion_<id>/
 * Cada serie tiene su foto (.jpg) y lo que se detectó y aceptó (.json).
 */
class Fotos(context: Context) {
    private val raiz = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir, "fotos")

    private fun carpeta(competicionId: Int) = File(raiz, "competicion_$competicionId")
    private fun base(competicionId: Int, inscripcionId: Int, serie: Int) =
        "insc${inscripcionId}_serie%02d".format(serie + 1).let { File(carpeta(competicionId), it) }

    fun jpg(cid: Int, insc: Int, serie: Int) = File(base(cid, insc, serie).path + ".jpg")
    private fun json(cid: Int, insc: Int, serie: Int) = File(base(cid, insc, serie).path + ".json")

    fun existe(cid: Int, insc: Int, serie: Int) = jpg(cid, insc, serie).exists()

    /** Series (empezando en 0) de una inscripción que tienen foto. */
    fun seriesConFoto(cid: Int, insc: Int): Set<Int> {
        val prefijo = "insc${insc}_serie"
        return carpeta(cid).list()?.filter { it.startsWith(prefijo) && it.endsWith(".jpg") }
            ?.mapNotNull { it.removePrefix(prefijo).removeSuffix(".jpg").toIntOrNull()?.minus(1) }?.toSet()
            ?: emptySet()
    }

    fun guardar(cid: Int, insc: Int, serie: Int, foto: Bitmap, d: Deteccion) {
        carpeta(cid).mkdirs()
        val f = jpg(cid, insc, serie)
        val tmp = File(f.path + ".tmp")
        tmp.outputStream().use { foto.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        tmp.renameTo(f)
        guardarDeteccion(cid, insc, serie, d)
    }

    fun guardarDeteccion(cid: Int, insc: Int, serie: Int, d: Deteccion) {
        carpeta(cid).mkdirs()
        json(cid, insc, serie).writeText(aJson(d).toString())
    }

    fun cargar(cid: Int, insc: Int, serie: Int): Pair<Bitmap, Deteccion?>? {
        val f = jpg(cid, insc, serie)
        if (!f.exists()) return null
        val bmp = BitmapFactory.decodeFile(f.path) ?: return null
        val d = try { deJson(JSONObject(json(cid, insc, serie).readText())) } catch (e: Exception) { null }
        return bmp to d
    }

    fun contar(cid: Int) = carpeta(cid).list()?.count { it.endsWith(".jpg") } ?: 0
    fun contarTodas() = raiz.listFiles()?.sumOf { c -> c.list()?.count { it.endsWith(".jpg") } ?: 0 } ?: 0
    fun borrar(cid: Int) { carpeta(cid).deleteRecursively() }
    fun borrarTodas() { raiz.deleteRecursively() }

    companion object {
        fun aJson(d: Deteccion): JSONObject = JSONObject()
            .put("tipo", d.tipo.name).put("calibre", d.calibreMm)
            .put("elipse", d.elipse?.let {
                JSONObject().put("cx", it.cx).put("cy", it.cy).put("a", it.a).put("b", it.b).put("angulo", it.angulo)
            } ?: JSONObject.NULL)
            .put("impactos", JSONArray(d.impactos.map {
                JSONObject().put("x", it.x).put("y", it.y).put("d", it.distanciaMm).put("valor", it.valor)
                    .put("interior", it.interior).put("dudoso", it.dudoso).put("manual", it.manual)
            }))
            .put("avisos", JSONArray(d.avisos))
            .put("anillos", JSONArray(d.anillos.map {
                JSONObject().put("r", it.radioMm).put("ox", it.ox).put("oy", it.oy).put("coef", JSONArray(it.coef))
            }))

        fun deJson(o: JSONObject): Deteccion {
            val e = if (o.isNull("elipse")) null else o.getJSONObject("elipse").let {
                Elipse(it.getDouble("cx"), it.getDouble("cy"), it.getDouble("a"), it.getDouble("b"), it.getDouble("angulo"))
            }
            val imp = o.getJSONArray("impactos").let { a ->
                (0 until a.length()).map { i ->
                    val it = a.getJSONObject(i)
                    Impacto(it.getDouble("x"), it.getDouble("y"), it.getDouble("d"), it.getInt("valor"),
                        it.getBoolean("interior"), it.getBoolean("dudoso"), it.optBoolean("manual"))
                }
            }
            val av = o.getJSONArray("avisos").let { a -> (0 until a.length()).map { a.getString(it) } }
            val an = o.optJSONArray("anillos")?.let { a ->
                (0 until a.length()).map { i ->
                    val it = a.getJSONObject(i)
                    val c = it.getJSONArray("coef")
                    AnilloMedido(it.getDouble("r"), it.getDouble("ox"), it.getDouble("oy"), (0 until c.length()).map { c.getDouble(it) })
                }
            } ?: emptyList()
            return Deteccion(TipoBlanco.valueOf(o.getString("tipo")), o.getDouble("calibre"), e, imp, av, an)
        }
    }
}
