package com.saveslot.app.render

import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The single GLES2 program the app draws with, plus the buffers for one model.
 *
 * The shading is a hand-rolled approximation rather than real PBR: two fixed directional lights, a
 * cheap specular term and a rim highlight, tuned so dark plastic and gold contacts stay legible on
 * a phone. Textured surfaces (the box-art label) are lit much more flatly so the artwork reads as
 * artwork rather than as a lit object.
 */
internal class CartridgeProgram {

    private var programId = 0
    private var attributePosition = 0
    private var attributeNormal = 0
    private var attributeUv = 0
    private var uniformModel = 0
    private var uniformViewProjection = 0
    private var uniformColor = 0
    private var uniformMetal = 0
    private var uniformRough = 0
    private var uniformTextured = 0
    private var uniformTexture = 0
    private var uniformCamera = 0
    private var uniformDetail = 0

    val isReady: Boolean get() = programId != 0

    fun compile() {
        val vertexShader = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SOURCE)
        val fragmentShader = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SOURCE)
        programId = GLES20.glCreateProgram()
        GLES20.glAttachShader(programId, vertexShader)
        GLES20.glAttachShader(programId, fragmentShader)
        GLES20.glLinkProgram(programId)
        val status = IntArray(1)
        GLES20.glGetProgramiv(programId, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(programId)
            GLES20.glDeleteProgram(programId)
            programId = 0
            error("Cartridge program link failed: $log")
        }
        // Shader objects are retained by the linked program; the handles are no longer needed.
        GLES20.glDeleteShader(vertexShader)
        GLES20.glDeleteShader(fragmentShader)

        attributePosition = GLES20.glGetAttribLocation(programId, "aPosition")
        attributeNormal = GLES20.glGetAttribLocation(programId, "aNormal")
        attributeUv = GLES20.glGetAttribLocation(programId, "aUv")
        uniformModel = GLES20.glGetUniformLocation(programId, "uModel")
        uniformViewProjection = GLES20.glGetUniformLocation(programId, "uViewProj")
        uniformColor = GLES20.glGetUniformLocation(programId, "uColor")
        uniformMetal = GLES20.glGetUniformLocation(programId, "uMetal")
        uniformRough = GLES20.glGetUniformLocation(programId, "uRough")
        uniformTextured = GLES20.glGetUniformLocation(programId, "uTextured")
        uniformTexture = GLES20.glGetUniformLocation(programId, "uTexture")
        uniformCamera = GLES20.glGetUniformLocation(programId, "uCamera")
        uniformDetail = GLES20.glGetUniformLocation(programId, "uDetail")
    }

    fun use() = GLES20.glUseProgram(programId)

    /**
     * How much surface micro-detail (plastic stipple, paper fibre, laminate ripple) to draw: 1 for
     * the close-up slot, lower for small renders, where fine noise would only alias into grain.
     */
    fun setCamera(viewProjection: FloatArray, cameraPosition: FloatArray, detail: Float = 1f) {
        GLES20.glUniform1f(uniformDetail, detail)
        GLES20.glUniformMatrix4fv(uniformViewProjection, 1, false, viewProjection, 0)
        GLES20.glUniform3fv(uniformCamera, 1, cameraPosition, 0)
        GLES20.glUniform1i(uniformTexture, 0)
    }

    fun draw(group: GpuGroup, modelMatrix: FloatArray, textureId: Int?) {
        GLES20.glUniformMatrix4fv(uniformModel, 1, false, modelMatrix, 0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, group.bufferId)

        GLES20.glEnableVertexAttribArray(attributePosition)
        GLES20.glVertexAttribPointer(attributePosition, 3, GLES20.GL_FLOAT, false, STRIDE_BYTES, 0)
        GLES20.glEnableVertexAttribArray(attributeNormal)
        GLES20.glVertexAttribPointer(attributeNormal, 3, GLES20.GL_FLOAT, false, STRIDE_BYTES, 3 * 4)
        GLES20.glEnableVertexAttribArray(attributeUv)
        GLES20.glVertexAttribPointer(attributeUv, 2, GLES20.GL_FLOAT, false, STRIDE_BYTES, 6 * 4)

        val textured = group.material == CartridgeModel.MATERIAL_BOXART && textureId != null
        GLES20.glUniform1i(uniformTextured, if (textured) 1 else 0)
        GLES20.glUniform3fv(uniformColor, 1, group.color, 0)
        GLES20.glUniform1f(uniformMetal, group.metalness)
        GLES20.glUniform1f(uniformRough, group.roughness)
        if (textured) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId!!)
        }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, group.vertexCount)
    }

    fun release() {
        if (programId != 0) {
            GLES20.glDeleteProgram(programId)
            programId = 0
        }
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            error("Shader compile failed: $log")
        }
        return shader
    }

    companion object {
        const val STRIDE_BYTES = CartridgeModel.VERTEX_STRIDE_FLOATS * 4

        private val VERTEX_SOURCE = """
            attribute vec3 aPosition;
            attribute vec3 aNormal;
            attribute vec2 aUv;
            uniform mat4 uModel;
            uniform mat4 uViewProj;
            varying vec3 vNormal;
            varying vec3 vWorld;
            varying vec2 vUv;
            void main() {
                vec4 world = uModel * vec4(aPosition, 1.0);
                vWorld = world.xyz;
                vNormal = normalize(mat3(uModel) * aNormal);
                vUv = aUv;
                gl_Position = uViewProj * world;
            }
        """.trimIndent()

        /**
         * Physically based shading in linear light, tone-mapped at the end.
         *
         * - GGX specular with Schlick Fresnel, so plastic has a real glancing-angle sheen and the
         *   gold contacts read as metal rather than yellow paint.
         * - A three-light studio (warm key, cool fill, back rim) plus an analytic "studio"
         *   environment — dark floor, grey walls, an overhead softbox — that the glossy slot and
         *   cartridge reflect as soft highlight bands, the way real moulded plastic does.
         * - A fine procedural grain varies roughness, for the stippled matte of moulded plastic.
         * - The label is a printed sticker under a thin laminate: diffuse artwork in linear space
         *   with its own sharp clear-coat highlight.
         * - ACES filmic tone mapping, then sRGB encoding.
         */
        private val FRAGMENT_SOURCE = """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            varying vec3 vNormal;
            varying vec3 vWorld;
            varying vec2 vUv;
            uniform vec3 uColor;
            uniform float uMetal;
            uniform float uRough;
            uniform bool uTextured;
            uniform sampler2D uTexture;
            uniform vec3 uCamera;
            uniform float uDetail;

            const float PI = 3.14159265;

            float hash(vec3 p) {
                p = fract(p * 0.3183099 + vec3(0.71, 0.113, 0.419));
                p *= 17.0;
                return fract(p.x * p.y * p.z * (p.x + p.y + p.z));
            }

            float ggx(float nh, float a) {
                float a2 = a * a;
                float d = nh * nh * (a2 - 1.0) + 1.0;
                return a2 / (PI * d * d);
            }

            float visibility(float nv, float nl, float a) {
                float k = a * 0.5;
                return 0.25 / ((nv * (1.0 - k) + k) * (nl * (1.0 - k) + k));
            }

            vec3 fresnel(vec3 f0, float c) {
                return f0 + (1.0 - f0) * pow(1.0 - c, 5.0);
            }

            // Studio surroundings, in linear radiance: what diffuse surfaces are lit by and what
            // glossy surfaces reflect. Blurrier (and dimmer at the peaks) as roughness rises.
            vec3 studio(vec3 dir, float rough) {
                float up = dir.y;
                vec3 c = mix(vec3(0.012, 0.013, 0.016), vec3(0.075, 0.08, 0.095), smoothstep(-0.5, 0.15, up));
                c = mix(c, vec3(0.20, 0.21, 0.24), smoothstep(0.25, 0.95, up));
                float spread = rough * 0.55;
                float softbox = smoothstep(0.86 - spread, 0.985 - spread * 0.5,
                    dot(dir, normalize(vec3(0.30, 0.80, 0.52))));
                c += vec3(2.6, 2.45, 2.2) * softbox * (1.0 - rough * 0.65);
                float strip = smoothstep(0.90 - spread, 0.99 - spread * 0.5,
                    dot(dir, normalize(vec3(-0.92, 0.18, 0.35))));
                c += vec3(0.55, 0.70, 1.05) * strip * (1.0 - rough * 0.7);
                // A large reflector card behind the camera, brighter towards its top edge: gives
                // camera-facing gloss (the slot's front) a soft sheen instead of a flat black.
                float card = smoothstep(0.55 - spread, 0.92, dir.z) * smoothstep(-0.25, 0.35, dir.y);
                c += vec3(0.62, 0.60, 0.58) * card * (1.0 - rough * 0.5);
                return c;
            }

            // Inverse-square falloff normalised to 1 at the model's centre.
            float falloff(vec3 lightPos) {
                vec3 toLight = lightPos - vWorld;
                vec3 toCentre = lightPos - vec3(0.0, 55.0, 0.0);
                return dot(toCentre, toCentre) / dot(toLight, toLight);
            }

            vec3 directLight(vec3 n, vec3 v, vec3 l, vec3 radiance, vec3 diffuseColor, vec3 f0, float a) {
                float nl = max(dot(n, l), 0.0);
                if (nl <= 0.0) return vec3(0.0);
                vec3 h = normalize(l + v);
                float nv = max(dot(n, v), 1e-3);
                float nh = max(dot(n, h), 0.0);
                vec3 f = fresnel(f0, max(dot(v, h), 0.0));
                vec3 spec = ggx(nh, a) * visibility(nv, nl, a) * f;
                return (diffuseColor * (1.0 - f) / PI + spec) * radiance * nl;
            }

            // Smooth value noise: soft, cell-free variation for stipple, fibre and ripple.
            float hash2(vec2 p) {
                p = fract(p * vec2(123.34, 456.21));
                p += dot(p, p + 45.32);
                return fract(p.x * p.y);
            }

            float vnoise(vec2 p) {
                vec2 i = floor(p);
                vec2 f = fract(p);
                f = f * f * (3.0 - 2.0 * f);
                float a = hash2(i);
                float b = hash2(i + vec2(1.0, 0.0));
                float c = hash2(i + vec2(0.0, 1.0));
                float d = hash2(i + vec2(1.0, 1.0));
                return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
            }

            // Tilts n by the slope of a noise field: a bump map without a texture.
            vec3 bump(vec3 n, vec2 p, float strength) {
                float h = vnoise(p);
                float hx = vnoise(p + vec2(0.35, 0.0));
                float hy = vnoise(p + vec2(0.0, 0.35));
                vec3 g = vec3(hx - h, hy - h, 0.0) * strength;
                return normalize(n - (g - n * dot(g, n)));
            }

            void main() {
                vec3 n = normalize(vNormal);
                vec3 v = normalize(uCamera - vWorld);
                // The model is drawn without face culling and its winding is not consistent, so
                // every normal is turned to face the viewer.
                if (dot(n, v) < 0.0) n = -n;

                vec3 albedo;
                float rough;
                float metal;
                vec3 coatNormal = n;
                float paper = 0.0;
                if (uTextured) {
                    // A printed sticker: a thin paper-white border, ink on paper, scuffed corners.
                    vec2 uv = vUv;
                    vec2 margin = vec2(0.022, 0.016);
                    vec2 art = (uv - margin) / (1.0 - 2.0 * margin);
                    vec2 edge = min(uv, 1.0 - uv) / vec2(1.0, 1.333);
                    float edgeDist = min(edge.x, edge.y);
                    float inArt = step(0.0, art.x) * step(art.x, 1.0) * step(0.0, art.y) * step(art.y, 1.0);
                    vec3 ink = pow(texture2D(uTexture, clamp(art, 0.0, 1.0)).rgb, vec3(2.2));
                    // Process inks cannot reach screen saturation; paper is never pure white.
                    float lum = dot(ink, vec3(0.2126, 0.7152, 0.0722));
                    ink = mix(vec3(lum), ink, 0.93);
                    vec3 paperWhite = vec3(0.82, 0.80, 0.75);
                    ink = mix(vec3(0.006, 0.0055, 0.007), paperWhite, ink);
                    // Paper fibre: two octaves of fine noise in the label's own space.
                    float fibre = vnoise(uv * vec2(420.0, 580.0)) * 0.6 + vnoise(uv * vec2(1300.0, 1800.0)) * 0.4;
                    paper = fibre;
                    albedo = mix(paperWhite, ink, inArt);
                    albedo *= 1.0 + (fibre - 0.5) * 0.10 * uDetail;
                    // Wear: the print rubbed off in patches near the edges and corners.
                    float wear = smoothstep(0.66, 0.86, vnoise(uv * vec2(26.0, 36.0)))
                        * (1.0 - smoothstep(0.0, 0.05, edgeDist));
                    albedo = mix(albedo, paperWhite * 0.92, wear * 0.55 * uDetail);
                    // Where the sticker meets the recess, a hairline of shadow under its lifted edge.
                    albedo *= mix(0.55, 1.0, smoothstep(0.0, 0.006, edgeDist));
                    rough = 0.62 + (fibre - 0.5) * 0.2;
                    metal = 0.0;
                    // The laminate is not glass-flat: a faint orange-peel ripple breaks up its gloss.
                    coatNormal = bump(n, uv * vec2(55.0, 75.0), 0.10 * uDetail);
                } else {
                    albedo = uColor;
                    // Moulded plastic: an EDM stipple that scatters the highlight into satin, plus a
                    // much slower variation of finish across the part.
                    vec2 p = vWorld.xy + vWorld.z * 0.73;
                    float stipple = vnoise(p * 4.2);
                    float drift = vnoise(p * 0.09);
                    rough = clamp(uRough + (stipple - 0.5) * 0.16 * uDetail + (drift - 0.5) * 0.08, 0.08, 1.0);
                    n = bump(n, p * 4.2, 0.13 * uDetail * (1.0 - uMetal));
                    albedo *= 0.96 + drift * 0.08;
                    metal = uMetal;
                }
                float nv = max(dot(n, v), 1e-3);
                float a = rough * rough;
                vec3 f0 = mix(vec3(0.04), albedo, metal);
                vec3 diffuseColor = albedo * (1.0 - metal);

                // Point lights with inverse-square falloff, so a flat face shades from the corner
                // nearest the key light to the far one, as under a real studio lamp.
                vec3 keyPos = vec3(190.0, 260.0, 210.0);
                vec3 fillPos = vec3(-260.0, 70.0, 220.0);
                vec3 rimPos = vec3(-60.0, 240.0, -260.0);
                vec3 keyDir = normalize(keyPos - vWorld);
                vec3 col = vec3(0.0);
                col += directLight(n, v, keyDir, vec3(4.4, 4.05, 3.55) * falloff(keyPos), diffuseColor, f0, a);
                col += directLight(n, v, normalize(fillPos - vWorld), vec3(0.75, 0.92, 1.25) * falloff(fillPos), diffuseColor, f0, a);
                col += directLight(n, v, normalize(rimPos - vWorld), vec3(4.0, 4.2, 4.8) * falloff(rimPos), diffuseColor, f0, a);

                // Image-based studio light: diffuse from around the normal, specular along the
                // reflection, weighted by a roughness-aware Fresnel.
                vec3 r = reflect(-v, n);
                vec3 fAmbient = f0 + (max(vec3(1.0 - rough), f0) - f0) * pow(1.0 - nv, 5.0);
                // Less wrap-around fill on the label, so its blacks stay ink-dark under the film.
                col += diffuseColor * studio(n, 1.0) * (1.0 - fAmbient) * (uTextured ? 0.35 : 0.55);
                col += studio(r, rough) * fAmbient;

                if (uTextured) {
                    // Keep the artwork legible with a soft front light, then the laminate's own
                    // satin reflection: sharp enough to read as film, broken up by its ripple.
                    col += albedo * 0.24;
                    vec3 rc = reflect(-v, coatNormal);
                    float cv = max(dot(coatNormal, v), 1e-3);
                    float coat = 0.04 + 0.96 * pow(1.0 - cv, 5.0);
                    col += studio(rc, 0.22) * coat * 0.85;
                    vec3 h = normalize(keyDir + v);
                    float glint = pow(max(dot(coatNormal, h), 0.0), 120.0);
                    col += vec3(1.0, 0.95, 0.88) * glint * (0.9 + paper * 0.5);
                }

                // ACES filmic curve (Narkowicz fit), then sRGB.
                col *= 0.95;
                col = clamp((col * (2.51 * col + 0.03)) / (col * (2.43 * col + 0.59) + 0.14), 0.0, 1.0);
                gl_FragColor = vec4(pow(col, vec3(1.0 / 2.2)), 1.0);
            }
        """.trimIndent()
    }
}

/** One uploaded vertex buffer with the material parameters it is drawn with. */
internal class GpuGroup(
    val role: String,
    val material: String,
    val color: FloatArray,
    val metalness: Float,
    val roughness: Float,
    val bufferId: Int,
    val vertexCount: Int,
)

/** Uploads every group of [model], optionally restricted to a single [role]. */
internal fun uploadModel(model: CartridgeModel, role: String? = null): List<GpuGroup> {
    val groups = mutableListOf<GpuGroup>()
    for (mesh in model.meshes) {
        if (role != null && mesh.role != role) continue
        for (group in mesh.groups) {
            if (group.vertices.isEmpty()) continue
            val buffer = ByteBuffer.allocateDirect(group.vertices.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    // One bulk copy rather than a put() per float.
                    put(group.vertices)
                    position(0)
                }
            val handles = IntArray(1)
            GLES20.glGenBuffers(1, handles, 0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, handles[0])
            GLES20.glBufferData(
                GLES20.GL_ARRAY_BUFFER,
                group.vertices.size * 4,
                buffer,
                GLES20.GL_STATIC_DRAW,
            )
            groups += GpuGroup(
                role = mesh.role,
                material = group.material,
                color = materialColor(group.material, group.color),
                metalness = materialMetalness(group.material, group.metalness),
                roughness = materialRoughness(group.material, group.roughness),
                bufferId = handles[0],
                vertexCount = group.vertices.size / CartridgeModel.VERTEX_STRIDE_FLOATS,
            )
        }
    }
    return groups
}

internal fun releaseGroups(groups: List<GpuGroup>) {
    if (groups.isEmpty()) return
    val handles = groups.map { it.bufferId }.toIntArray()
    GLES20.glDeleteBuffers(handles.size, handles, 0)
}

/** Uploads [bitmap] as the box-art texture, returning the new texture handle. */
internal fun uploadTexture(bitmap: Bitmap): Int {
    val handles = IntArray(1)
    GLES20.glGenTextures(1, handles, 0)
    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, handles[0])
    // Covers are drawn at roughly their own size and never tiled, so linear filtering with
    // clamped edges is enough and avoids needing power-of-two mipmaps.
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
    return handles[0]
}

internal fun releaseTexture(textureId: Int) {
    if (textureId != 0) GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
}
