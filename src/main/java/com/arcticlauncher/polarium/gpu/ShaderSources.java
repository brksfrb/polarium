//#if MC >= 26.2
package com.arcticlauncher.polarium.gpu;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Polarium's vertex shaders, made from the game's own when they're loaded
 * (so they follow it, and resource packs that change it): the game's shader
 * is kept as it is, except that its vertex inputs become plain variables and
 * its main() is renamed; Polarium's part (from its jar) works those inputs out
 * from its per-entity data and then runs the game's main().
 */
public final class ShaderSources {
	/** Polarium's shader → the game's shader it's made from, and Polarium's part. */
	private record Made(Identifier from, String part) {}

	private static final java.util.Map<Identifier, Made> MADE = java.util.Map.of(
			ModelMesh.SHADER, new Made(Identifier.withDefaultNamespace("core/entity"), "/polarium/entity_instanced.glsl"),
			ModelMesh.GLINT_SHADER, new Made(Identifier.withDefaultNamespace("core/glint"), "/polarium/entity_instanced.glsl"),
			ItemMesh.SHADER, new Made(Identifier.withDefaultNamespace("core/item"), "/polarium/item_instanced.glsl"),
			ItemMesh.ENTITY_SHADER, new Made(Identifier.withDefaultNamespace("core/entity"), "/polarium/item_instanced.glsl"),
			ItemMesh.GLINT_SHADER, new Made(Identifier.withDefaultNamespace("core/glint"), "/polarium/item_instanced.glsl"),
			GpuText.TEXT_SHADER, new Made(Identifier.withDefaultNamespace("core/text"), "/polarium/text_pooled.glsl"),
			GpuText.BACKGROUND_SHADER, new Made(Identifier.withDefaultNamespace("core/text_background"), "/polarium/text_background_pooled.glsl"));
	/** The game's vertex inputs that Polarium supplies (as minecraft_Position, …). */
	private static final String INPUTS = "Position|Color|UV0|UV1|UV2|Normal";
	private static final Pattern VERSION = Pattern.compile("(?m)^#version[^\\n]*\\n");
	// 26.3 writes them with their location: layout(location = 0) in vec3 Position;
	private static final Pattern INPUT_DECLARATION = Pattern.compile(
			"(?m)^[ \\t]*(?:layout[ \\t]*\\([^)]*\\)[ \\t]*)?in[ \\t]+\\w+[ \\t]+(?:" + INPUTS + ")[ \\t]*;[^\\n]*$");
	/** One of Polarium's own vertex inputs (26.3 needs each one's location). */
	private static final Pattern OWN_INPUT = Pattern.compile("(?m)^in[ \\t]");
	private static final Pattern INSTANCE_ID = Pattern.compile("\\bgl_InstanceID\\b");
	private static final Pattern INPUT_USE = Pattern.compile("\\b(" + INPUTS + ")\\b");
	private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*\\)");
	private static final String HEADER = """
			vec3 minecraft_Position = vec3(0.0);
			vec4 minecraft_Color = vec4(1.0);
			vec2 minecraft_UV0 = vec2(0.0);
			ivec2 minecraft_UV1 = ivec2(0);
			ivec2 minecraft_UV2 = ivec2(0);
			vec3 minecraft_Normal = vec3(0.0, 1.0, 0.0);
			void minecraft_main();
			""";

	private ShaderSources() {}


	public static final Identifier TERRAIN_SHADER = Identifier.withDefaultNamespace("core/terrain");
	public static final Identifier TERRAIN_MULTIDRAW_SHADER = Identifier.fromNamespaceAndPath("polarium", "core/terrain_multidraw");
	private static final Pattern CHUNK_VISIBILITY = Pattern.compile("\\bChunkVisibility\\b");
	//#if MC >= 26.4
	// 26.4 keeps sampleNearest/sampleRGSS in texture_sampling.glsl, included before terrainglobals.glsl
	// declares TextureSize: the rewrite (written for 26.2/26.3) would not compile there if it ever matched.
	private static final boolean OPT_TERRAIN_SHADER = false;
	//#else
	private static final boolean OPT_TERRAIN_SHADER = !"false".equals(System.getProperty("polarium.terrainShaderOpt"));
	//#endif

	/**
	 * Losslessly optimizes vanilla {@code core/terrain.fsh} when the exact
	 * vanilla sampling/main snippets are present (leaves custom shader packs
	 * untouched):
	 * <ul>
	 *   <li>Eliminates redundant {@code 1.0/TextureSize}, {@code uv/pixelSize},
	 *       and {@code sqrt}+division in {@code sampleNearest} using
	 *       {@code inversesqrt}.</li>
	 *   <li>Early-outs unused branches in {@code sampleRGSS} (1 fetch instead
	 *       of 9 when {@code blendFactor <= 0}, skips {@code sampleNearest}
	 *       when {@code blendFactor >= 1}, skips high-mip 4 fetches when
	 *       {@code mipBlend <= 0}).</li>
	 *   <li>Skips chunk fade {@code mix} when {@code ChunkVisibility >= 1.0}
	 *       (uniform across every wavefront for loaded chunks) and skips fog
	 *       divisions when closer than both fog start distances.</li>
	 * </ul>
	 */

	public static @Nullable String terrainMultiDrawVertex(@Nullable String source) {
		if (source == null) {
			return null;
		}
		String oldPos = "vec3 pos = Position + (ChunkPosition - CameraBlockPos) + CameraOffset;";
		if (!source.contains(oldPos)) {
			return null;
		}
		Matcher ver = VERSION.matcher(source);
		if (!ver.find()) {
			return null;
		}
		String decls = """
				#extension GL_ARB_shader_draw_parameters : require
				uniform samplerBuffer PolariumInstances;
				flat out float polarium_ChunkVisibility;
				""";
		StringBuilder out = new StringBuilder(source.length() + 256);
		out.append(source, 0, ver.end()).append(decls).append(source, ver.end(), source.length());
		String result = out.toString().replace(oldPos, """
				vec4 polarium_sec = texelFetch(PolariumInstances, gl_BaseInstanceARB);
				    vec3 pos = Position + polarium_sec.xyz + CameraOffset;
				    polarium_ChunkVisibility = polarium_sec.w;""");
		String oldMvp = "gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);";
		if (!result.contains(oldMvp)) {
			return null;
		}
		result = result.replace(oldMvp, "gl_Position = ModelViewMat * vec4(pos, 1.0);");
		String oldFog = """
				sphericalVertexDistance = fog_spherical_distance(pos);
				    cylindricalVertexDistance = fog_cylindrical_distance(pos);""";
		String newFog = """
				float polarium_xz2 = dot(pos.xz, pos.xz);
				    sphericalVertexDistance = sqrt(polarium_xz2 + pos.y * pos.y);
				    cylindricalVertexDistance = max(sqrt(polarium_xz2), abs(pos.y));""";
		result = result.replace(oldFog, newFog);
		return result;
	}

	public static @Nullable String terrainMultiDrawFragment(@Nullable String source) {
		if (source == null) {
			return null;
		}
		String opt = optimizeFragment(TERRAIN_SHADER, source);
		if (opt == null || !opt.contains("ChunkVisibility")) {
			return null;
		}
		Matcher ver = VERSION.matcher(opt);
		if (!ver.find()) {
			return null;
		}
		int mainIdx = opt.indexOf("void main()");
		if (mainIdx < 0) {
			return null;
		}
		String head = opt.substring(0, mainIdx);
		String tail = CHUNK_VISIBILITY.matcher(opt.substring(mainIdx)).replaceAll("polarium_ChunkVisibility");
		StringBuilder out = new StringBuilder(opt.length() + 64);
		out.append(head, 0, ver.end()).append("flat in float polarium_ChunkVisibility;\n")
				.append(head, ver.end(), head.length()).append(tail);
		return out.toString();
	}

	public static @Nullable String optimizeFragment(Identifier id, @Nullable String source) {
		if (!OPT_TERRAIN_SHADER || source == null || !TERRAIN_SHADER.equals(id)) {
			return source;
		}
		String oldNearest = """
				vec4 sampleNearest(sampler2D source, vec2 uv, vec2 pixelSize, vec2 du, vec2 dv, vec2 texelScreenSize) {
				    // Convert our UV back up to texel coordinates and find out how far over we are from the center of each pixel
				    vec2 uvTexelCoords = uv / pixelSize;
				    vec2 texelCenter = round(uvTexelCoords) - 0.5f;
				    vec2 texelOffset = uvTexelCoords - texelCenter;

				    // Move our offset closer to the texel center based on texel size on screen
				    texelOffset = (texelOffset - 0.5f) * pixelSize / texelScreenSize + 0.5f;
				    texelOffset = clamp(texelOffset, 0.0f, 1.0f);

				    uv = (texelCenter + texelOffset) * pixelSize;
				    return textureGrad(source, uv, du, dv);
				}""";
		String newNearest = """
				vec4 sampleNearest(sampler2D source, vec2 uv, vec2 pixelSize, vec2 du, vec2 dv, vec2 texelScreenSize) {
				    vec2 texSize = vec2(TextureSize);
				    vec2 uvTexelCoords = uv * texSize;
				    vec2 texelCenter = round(uvTexelCoords) - 0.5f;
				    vec2 texelOffset = uvTexelCoords - texelCenter;
				    texelOffset = clamp((texelOffset - 0.5f) * pixelSize / texelScreenSize + 0.5f, 0.0f, 1.0f);
				    return textureGrad(source, (texelCenter + texelOffset) * pixelSize, du, dv);
				}""";
		String oldRgssTail = """
				    float duLength = length(du);
				    float dvLength = length(dv);
				    float minDerivative = min(duLength, dvLength);
				    float maxDerivative = max(duLength, dvLength);

				    float effectiveDerivative = sqrt(minDerivative * maxDerivative);

				    float mipLevelExact = max(0.0, log2(effectiveDerivative / minPixelSize));

				    float mipLevelLow = floor(mipLevelExact);
				    float mipLevelHigh = mipLevelLow + 1.0;
				    float mipBlend = fract(mipLevelExact);

				    const vec2 offsets[4] = vec2[](
				    vec2(0.125, 0.375),
				    vec2(-0.125, -0.375),
				    vec2(0.375, -0.125),
				    vec2(-0.375, 0.125)
				    );

				    vec4 rgssColorLow = vec4(0.0);
				    vec4 rgssColorHigh = vec4(0.0);
				    for (int i = 0; i < 4; ++i) {
				        vec2 sampleUV = uv + offsets[i] * pixelSize;
				        rgssColorLow += textureLod(source, sampleUV, mipLevelLow);
				        rgssColorHigh += textureLod(source, sampleUV, mipLevelHigh);
				    }
				    rgssColorLow *= 0.25;
				    rgssColorHigh *= 0.25;

				    vec4 rgssColor = mix(rgssColorLow, rgssColorHigh, mipBlend);

				    vec4 nearestColor = sampleNearest(source, uv, pixelSize, du, dv, texelScreenSize);

				    return mix(nearestColor, rgssColor, blendFactor);""";
		String newRgssTail = """
				    if (blendFactor <= 0.0) {
				        return sampleNearest(source, uv, pixelSize, du, dv, texelScreenSize);
				    }
				    float effectiveDerivative = pow(dot(du, du) * dot(dv, dv), 0.25);
				    float mipLevelExact = max(0.0, log2(effectiveDerivative / minPixelSize));
				    float mipLevelLow = floor(mipLevelExact);
				    float mipBlend = fract(mipLevelExact);

				    const vec2 offsets[4] = vec2[](
				        vec2(0.125, 0.375),
				        vec2(-0.125, -0.375),
				        vec2(0.375, -0.125),
				        vec2(-0.375, 0.125)
				    );

				    vec4 rgssColorLow = vec4(0.0);
				    vec4 rgssColorHigh = vec4(0.0);
				    if (mipBlend <= 0.0) {
				        for (int i = 0; i < 4; ++i) {
				            rgssColorLow += textureLod(source, uv + offsets[i] * pixelSize, mipLevelLow);
				        }
				        rgssColorLow *= 0.25;
				    } else {
				        float mipLevelHigh = mipLevelLow + 1.0;
				        for (int i = 0; i < 4; ++i) {
				            vec2 sampleUV = uv + offsets[i] * pixelSize;
				            rgssColorLow += textureLod(source, sampleUV, mipLevelLow);
				            rgssColorHigh += textureLod(source, sampleUV, mipLevelHigh);
				        }
				        rgssColorLow = mix(rgssColorLow, rgssColorHigh, mipBlend) * 0.25;
				    }
				    if (blendFactor >= 1.0) {
				        return rgssColorLow;
				    }
				    vec4 nearestColor = sampleNearest(source, uv, pixelSize, du, dv, texelScreenSize);
				    return mix(nearestColor, rgssColorLow, blendFactor);""";
		String oldMain = """
				void main() {
				    vec4 color = (UseRgss == 1 ? sampleRGSS(Sampler0, texCoord0, 1.0f / TextureSize) : sampleNearest(Sampler0, texCoord0, 1.0f / TextureSize)) * vertexColor;
				    color = mix(FogColor * vec4(1, 1, 1, color.a), color, ChunkVisibility);
				#ifdef ALPHA_CUTOUT
				    if (color.a < ALPHA_CUTOUT) {
				        discard;
				    }
				#endif
				    fragColor = apply_fog(color, sphericalVertexDistance, cylindricalVertexDistance, FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
				}""";
		String newMain = """
				void main() {
				    vec2 pixelSize = 1.0f / vec2(TextureSize);
				    vec4 color = (UseRgss == 1 ? sampleRGSS(Sampler0, texCoord0, pixelSize) : sampleNearest(Sampler0, texCoord0, pixelSize)) * vertexColor;
				    if (ChunkVisibility < 1.0) {
				        color.rgb = mix(FogColor.rgb, color.rgb, ChunkVisibility);
				    }
				#ifdef ALPHA_CUTOUT
				    if (color.a < ALPHA_CUTOUT) {
				        discard;
				    }
				#endif
				    if (cylindricalVertexDistance <= FogRenderDistanceStart && sphericalVertexDistance <= FogEnvironmentalStart) {
				        fragColor = color;
				    } else {
				        fragColor = apply_fog(color, sphericalVertexDistance, cylindricalVertexDistance, FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
				    }
				}""";
		String out = source;
		if (out.contains(oldNearest)) {
			out = out.replace(oldNearest, newNearest);
		}
		if (out.contains(oldRgssTail)) {
			out = out.replace(oldRgssTail, newRgssTail);
		}
		if (out.contains(oldMain)) {
			out = out.replace(oldMain, newMain);
		}
		return out;
	}

	/** Whether {@code id} is one of Polarium's vertex shaders. */
	public static boolean ours(Identifier id) {
		return MADE.containsKey(id);
	}

	/**
	 * The source of one of Polarium's vertex shaders, made from the game's
	 * ({@code gameSource}: a loaded vertex shader's source, imports resolved).
	 */
	public static String vertex(Identifier id, Function<Identifier, @Nullable String> gameSource) {
		Made made = MADE.get(id);
		String game = gameSource.apply(made.from());
		if (game == null) {
			throw new IllegalStateException("the game's " + made.from() + " shader isn't loaded");
		}
		return adapt(game, read(made.part()), made.from());
	}

	/** The game's shader with its inputs supplied by {@code part} (which defines polarium_main). */
	static String adapt(String game, String part, Identifier from) {
		Matcher version = VERSION.matcher(game);
		if (!version.find()) {
			throw new IllegalStateException(from + " has no #version line");
		}
		String body = game.substring(version.end());
		body = INPUT_DECLARATION.matcher(body).replaceAll("");
		Matcher main = MAIN.matcher(body);
		if (!main.find()) {
			throw new IllegalStateException(from + " has no main()");
		}
		int at = main.start();
		if (main.find()) {
			throw new IllegalStateException(from + " has more than one main()");
		}
		body = body.substring(0, at) + "void minecraft_main()" + body.substring(at).replaceFirst(MAIN.pattern(), "");
		body = INPUT_USE.matcher(body).replaceAll("minecraft_$1");
		//#if MC >= 26.3
		part = forSpirv(part);
		//#endif
		return game.substring(0, version.end()) + HEADER + body + "\n" + part + "\nvoid main() {\n    polarium_main();\n}\n";
	}

	/**
	 * 26.3 compiles shaders to SPIR-V: every vertex input names its location (the game matches inputs
	 * to the vertex format by name, so any distinct ones do), and the instance number is
	 * gl_InstanceIndex (the same as gl_InstanceID here: Polarium's draws start at instance 0).
	 */
	static String forSpirv(String part) {
		Matcher input = OWN_INPUT.matcher(part);
		StringBuilder out = new StringBuilder();
		int location = 0;
		while (input.find()) {
			input.appendReplacement(out, "layout(location = " + location++ + ") in ");
		}
		input.appendTail(out);
		return INSTANCE_ID.matcher(out.toString()).replaceAll("gl_InstanceIndex");
	}

	private static String read(String file) {
		try (InputStream in = ShaderSources.class.getResourceAsStream(file)) {
			if (in == null) {
				throw new IllegalStateException(file + " is missing from the jar");
			}
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
//#endif
