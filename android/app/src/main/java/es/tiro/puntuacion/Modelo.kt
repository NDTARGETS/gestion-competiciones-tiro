package es.tiro.puntuacion

import org.json.JSONArray
import org.json.JSONObject

/** Puntuaciones en décimas: 10.4 -> 104, un 9 en pistola -> 90. */
data class Modalidad(
    val id: Int,
    val codigo: String,
    val nombre: String,
    val disparos: Int,
    val porSerie: Int,
    val decimales: Boolean,
    val maxDecimas: Int,
    val interiores: String,       // "ninguno", "diez", "x", "v"
    val nombreInterior: String,   // "10 int.", "X", "V"
) {
    val tieneInteriores get() = interiores != "ninguno"
    val series get() = (disparos + porSerie - 1) / porSerie

    /** Solo un disparo del valor máximo entero puede ser interior. */
    fun interiorPermitido(decimas: Int) = tieneInteriores && decimas >= (maxDecimas / 10) * 10

    fun valorValido(decimas: Int): Boolean {
        if (decimas < 0 || decimas > maxDecimas) return false
        if (!decimales && decimas % 10 != 0) return false
        if (decimales && decimas in 1..9) return false
        return true
    }
}

data class Disparo(val decimas: Int, val interior: Boolean)

data class Puesto(
    val puesto: Int,
    val inscripcionId: Int,
    val modalidadId: Int,
    val categoria: String,
    val dorsal: String,
    val deportista: String,
    val disparos: Map<Int, Disparo>,
) {
    val total get() = disparos.values.sumOf { it.decimas }
    val interiores get() = disparos.values.count { it.interior }
    fun serie(s: Int, porSerie: Int) =
        (s * porSerie + 1..(s + 1) * porSerie).sumOf { disparos[it]?.decimas ?: 0 }
}

data class Entrada(
    val id: Int,
    val numero: Int,
    val horaInicio: String,
    val estado: String,
    val puestos: List<Puesto>,
) {
    val cerrada get() = estado == "cerrada"
}

data class Paquete(
    val competicionId: Int,
    val nombre: String,
    val fecha: String,
    val modalidades: Map<Int, Modalidad>,
    val entradas: List<Entrada>,
) {
    fun puesto(inscripcionId: Int): Puesto? =
        entradas.firstNotNullOfOrNull { e -> e.puestos.firstOrNull { it.inscripcionId == inscripcionId } }

    fun entradaDe(inscripcionId: Int): Entrada? =
        entradas.firstOrNull { e -> e.puestos.any { it.inscripcionId == inscripcionId } }

    /** Aplica una anotación (o un borrado si decimas es null). */
    fun aplicar(op: Operacion): Paquete = copy(entradas = entradas.map { e ->
        e.copy(puestos = e.puestos.map { p ->
            if (p.inscripcionId != op.inscripcionId) p
            else {
                val nuevos = p.disparos.toMutableMap()
                if (op.decimas == null) nuevos.remove(op.numero)
                else nuevos[op.numero] = Disparo(op.decimas, op.interior)
                p.copy(disparos = nuevos)
            }
        })
    })
}

/** Una anotación pendiente de enviar al PC. */
data class Operacion(
    val opId: String,
    val inscripcionId: Int,
    val numero: Int,
    val decimas: Int?,
    val interior: Boolean,
)

data class Rechazo(val op: Operacion, val motivo: String, val descripcion: String)

data class Estado(
    val url: String? = null,
    val clave: String? = null,
    val tabletId: String,
    val tabletNombre: String = "Tablet",
    val paquete: Paquete? = null,
    val cola: List<Operacion> = emptyList(),
    val rechazadas: List<Rechazo> = emptyList(),
    val clubNombre: String = "",
    val clubLogo: String? = null,   // imagen en base64
) {
    val emparejada get() = !url.isNullOrBlank() && !clave.isNullOrBlank()
}

fun formatear(decimas: Int, decimales: Boolean): String =
    if (decimales) "${decimas / 10}.${decimas % 10}" else "${decimas / 10}"

// ---------- JSON (mismo formato que devuelve el PC) ----------

object Json {
    fun paquete(o: JSONObject): Paquete {
        val c = o.getJSONObject("competicion")
        val mods = o.getJSONArray("modalidades").objetos().map { m ->
            Modalidad(
                id = m.getInt("id"), codigo = m.getString("codigo"), nombre = m.getString("nombre"),
                disparos = m.getInt("disparos"), porSerie = m.getInt("disparos_por_serie"),
                decimales = m.getBoolean("decimales"), maxDecimas = m.getInt("max_decimas"),
                interiores = m.getString("interiores"), nombreInterior = m.getString("nombre_interior"),
            )
        }.associateBy { it.id }
        val entradas = o.getJSONArray("entradas").objetos().map { e ->
            Entrada(
                id = e.getInt("id"), numero = e.getInt("numero"),
                horaInicio = e.optString("hora_inicio", ""), estado = e.getString("estado"),
                puestos = e.getJSONArray("puestos").objetos().map { p ->
                    Puesto(
                        puesto = p.getInt("puesto"), inscripcionId = p.getInt("inscripcion_id"),
                        modalidadId = p.getInt("modalidad_id"), categoria = p.optString("categoria", ""),
                        dorsal = p.optString("dorsal", ""), deportista = p.getString("deportista"),
                        disparos = p.getJSONArray("disparos").objetos().associate { d ->
                            d.getInt("numero") to Disparo(d.getInt("decimas"), d.getBoolean("interior"))
                        },
                    )
                },
            )
        }
        return Paquete(c.getInt("id"), c.getString("nombre"), c.optString("fecha", ""), mods, entradas)
    }

    fun paquete(p: Paquete): JSONObject = JSONObject()
        .put("competicion", JSONObject().put("id", p.competicionId).put("nombre", p.nombre).put("fecha", p.fecha))
        .put("modalidades", JSONArray(p.modalidades.values.map { m ->
            JSONObject().put("id", m.id).put("codigo", m.codigo).put("nombre", m.nombre)
                .put("disparos", m.disparos).put("disparos_por_serie", m.porSerie)
                .put("decimales", m.decimales).put("max_decimas", m.maxDecimas)
                .put("interiores", m.interiores).put("nombre_interior", m.nombreInterior)
        }))
        .put("entradas", JSONArray(p.entradas.map { e ->
            JSONObject().put("id", e.id).put("numero", e.numero).put("hora_inicio", e.horaInicio)
                .put("estado", e.estado)
                .put("puestos", JSONArray(e.puestos.map { pu ->
                    JSONObject().put("puesto", pu.puesto).put("inscripcion_id", pu.inscripcionId)
                        .put("modalidad_id", pu.modalidadId).put("categoria", pu.categoria)
                        .put("dorsal", pu.dorsal).put("deportista", pu.deportista)
                        .put("disparos", JSONArray(pu.disparos.toSortedMap().map { (n, d) ->
                            JSONObject().put("numero", n).put("decimas", d.decimas).put("interior", d.interior)
                        }))
                }))
        }))

    fun operacion(op: Operacion): JSONObject = JSONObject()
        .put("op_id", op.opId).put("inscripcion_id", op.inscripcionId).put("numero", op.numero)
        .put("decimas", op.decimas ?: JSONObject.NULL).put("interior", op.interior)

    fun operacion(o: JSONObject) = Operacion(
        opId = o.getString("op_id"), inscripcionId = o.getInt("inscripcion_id"), numero = o.getInt("numero"),
        decimas = if (o.isNull("decimas")) null else o.getInt("decimas"), interior = o.getBoolean("interior"),
    )

    fun estado(e: Estado): JSONObject = JSONObject()
        .put("url", e.url ?: JSONObject.NULL).put("clave", e.clave ?: JSONObject.NULL)
        .put("tablet_id", e.tabletId).put("tablet_nombre", e.tabletNombre)
        .put("club_nombre", e.clubNombre).put("club_logo", e.clubLogo ?: JSONObject.NULL)
        .put("paquete", e.paquete?.let { paquete(it) } ?: JSONObject.NULL)
        .put("cola", JSONArray(e.cola.map { operacion(it) }))
        .put("rechazadas", JSONArray(e.rechazadas.map {
            JSONObject().put("op", operacion(it.op)).put("motivo", it.motivo).put("descripcion", it.descripcion)
        }))

    fun estado(o: JSONObject) = Estado(
        url = o.optString("url").takeUnless { o.isNull("url") || it.isBlank() },
        clave = o.optString("clave").takeUnless { o.isNull("clave") || it.isBlank() },
        tabletId = o.getString("tablet_id"),
        tabletNombre = o.optString("tablet_nombre", "Tablet"),
        clubNombre = o.optString("club_nombre", ""),
        clubLogo = if (o.isNull("club_logo")) null else o.optString("club_logo").ifBlank { null },
        paquete = if (o.isNull("paquete")) null else paquete(o.getJSONObject("paquete")),
        cola = o.getJSONArray("cola").objetos().map { operacion(it) },
        rechazadas = o.getJSONArray("rechazadas").objetos().map {
            Rechazo(operacion(it.getJSONObject("op")), it.getString("motivo"), it.optString("descripcion", ""))
        },
    )

    private fun JSONArray.objetos(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
}
