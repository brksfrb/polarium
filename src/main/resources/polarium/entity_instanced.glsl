// Polarium: entity models drawn instanced. Vertices arrive in their model
// part's own space and are placed here, on the GPU: each part's matrix, and
// each entity's color, overlay and light, come from PolariumInstances. One
// draw covers every entity sharing a model and texture (gl_InstanceID picks
// the entity). The game's own entity shader (core/entity) does the rest.

// x: this draw's first texel in PolariumInstances; y: texels per entity.
layout(std140) uniform PolariumDraw {
    ivec4 PolariumBase;
};

// Per entity: color, then (overlay u, v, light u, v), then where its texture
// is (u, v offset and scale: a cell of Polarium's skin atlas, or 0, 0, 1, 1),
// then where its parts' poses are (x: -1 right after this header; else the
// texel they start at, another entity's: armor posed exactly like the body it's
// on uses the body's; y: 1 if they're in the skeleton format), then the poses.
//
// Each part's matrix: three texels per model part (3 rows of 4).
//
// Skeleton format (player models): the root pose (3 rows), which parts are
// drawn (a bit per part), then per moving part (head, body, arms, legs)
// x, y, z, xRot / yRot, zRot, xScale, yScale / zScale; every other part sits
// on its moving part (or the root) unposed. A part's matrix is worked out as
// ModelPart.translateAndRotate does it. Normals use the pose's inverse
// transpose, which is what Minecraft's normal matrix is.
uniform samplerBuffer PolariumInstances;

in vec3 Position;
in vec2 UV0;
in ivec2 UV1; // x: the vertex's model part; y: its moving part (skeleton format; 6: the root)
in vec3 Normal;

// Closed-form rotationZYX(z, y, x): Rz * Ry * Rx (column-major).
mat3 polarium_rotation(float x, float y, float z) {
    float sx = sin(x);
    float cx = cos(x);
    float sy = sin(y);
    float cy = cos(y);
    float sz = sin(z);
    float cz = cos(z);
    return mat3(
        cz * cy, sz * cy, -sy,
        cz * sy * sx - sz * cx, sz * sy * sx + cz * cx, cy * sx,
        cz * sy * cx + sz * sx, sz * sy * cx - cz * sx, cy * cx
    );
}

// Fast normal transform equivalent to normalize(transpose(inverse(m)) * n) via cofactor matrix.
vec3 polarium_normal(mat3 m, vec3 n) {
    vec3 c0 = cross(m[1], m[2]);
    vec3 c1 = cross(m[2], m[0]);
    vec3 c2 = cross(m[0], m[1]);
    float det = dot(m[0], c0);
    vec3 transformed = mat3(c0, c1, c2) * n;
    return normalize(det < 0.0 ? -transformed : transformed);
}

void polarium_main() {
    int entity = PolariumBase.x + gl_InstanceID * PolariumBase.y;
    vec4 partsWhere = texelFetch(PolariumInstances, entity + 3);
    int block = partsWhere.x < 0.0 ? entity + 4 : int(partsWhere.x);
    vec3 position;
    vec3 normal;
    if (partsWhere.y > 0.5) {
        int drawn = int(texelFetch(PolariumInstances, block + 3).x);
        if (((drawn >> UV1.x) & 1) == 0) {
            // Hidden part: skip root/part fetches, trig, and matrix math entirely.
            minecraft_Position = vec3(0.0);
            minecraft_Normal = Normal;
            minecraft_Color = vec4(0.0);
            minecraft_UV0 = vec2(0.0);
            minecraft_UV1 = ivec2(0);
            minecraft_UV2 = ivec2(0);
            minecraft_main();
            gl_Position = vec4(0.0, 0.0, 2.0, 1.0);
            return;
        }
        vec4 root0 = texelFetch(PolariumInstances, block);
        vec4 root1 = texelFetch(PolariumInstances, block + 1);
        vec4 root2 = texelFetch(PolariumInstances, block + 2);
        vec3 local = Position;
        mat3 linear = transpose(mat3(root0.xyz, root1.xyz, root2.xyz));
        if (UV1.y < 6) {
            int at = block + 4 + UV1.y * 3;
            vec4 a = texelFetch(PolariumInstances, at);
            vec4 b = texelFetch(PolariumInstances, at + 1);
            vec4 c = texelFetch(PolariumInstances, at + 2);
            mat3 part;
            if (a.w != 0.0 || b.x != 0.0 || b.y != 0.0) {
                mat3 rot = polarium_rotation(a.w, b.x, b.y);
                part = mat3(rot[0] * b.z, rot[1] * b.w, rot[2] * c.x);
            } else {
                part = mat3(b.z, 0.0, 0.0, 0.0, b.w, 0.0, 0.0, 0.0, c.x);
            }
            local = a.xyz * 0.0625 + part * Position;
            linear = linear * part;
        }
        vec4 placed = vec4(local, 1.0);
        position = vec3(dot(root0, placed), dot(root1, placed), dot(root2, placed));
        normal = polarium_normal(linear, Normal);
    } else {
        int part = block + UV1.x * 3;
        vec4 row0 = texelFetch(PolariumInstances, part);
        vec4 row1 = texelFetch(PolariumInstances, part + 1);
        vec4 row2 = texelFetch(PolariumInstances, part + 2);
        vec4 local = vec4(Position, 1.0);
        mat3 linear = transpose(mat3(row0.xyz, row1.xyz, row2.xyz));
        position = vec3(dot(row0, local), dot(row1, local), dot(row2, local));
        normal = polarium_normal(linear, Normal);
    }

    vec4 color = texelFetch(PolariumInstances, entity);
    vec4 coords = texelFetch(PolariumInstances, entity + 1);
    vec4 placement = texelFetch(PolariumInstances, entity + 2);
    minecraft_Position = position;
    minecraft_Normal = normal;
    minecraft_Color = color;
    minecraft_UV0 = placement.xy + UV0 * placement.zw;
    minecraft_UV1 = ivec2(coords.xy);
    minecraft_UV2 = ivec2(coords.zw);
    minecraft_main();
}
