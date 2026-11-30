// Sequin pillow fragment shader.
// The version / precision header is prepended at load time
// (GLSL ES 3.00 on the phone, desktop GLSL for previews).
//
// Every pixel works out which sequins cover it (they overlap like fish
// scales, upper rows on top), composites them front-to-back with analytic
// anti-aliasing, and shades each one as a polished metal disc reflecting
// a small "room" that turns with the phone.

uniform vec2  uRes;      // surface size in pixels
uniform float uDiam;     // sequin diameter in pixels
uniform vec2  uPitch;    // x: spacing inside a row, y: spacing between rows (pixels)
uniform vec2  uOrigin;   // grid offset (pixels)
uniform ivec2 uGrid;     // columns, rows
uniform sampler2D uState;// per sequin: r = flip angle, g = lift angle
uniform mat3  uRot;      // phone -> world rotation (world z = up)

out vec4 fragColor;

const float PI = 3.14159265;

// ---------------------------------------------------------------- random
uint hashu(uint x) {
    x ^= x >> 16; x *= 0x7feb352du;
    x ^= x >> 15; x *= 0x846ca68bu;
    x ^= x >> 16;
    return x;
}
vec4 rnd4(ivec2 c) {
    uint h0 = hashu(uint(c.x) * 1973u + uint(c.y) * 9277u + 26699u);
    uint h1 = hashu(h0 ^ 0x9e3779b9u);
    uint h2 = hashu(h1 ^ 0x85ebca6bu);
    uint h3 = hashu(h2 ^ 0xc2b2ae35u);
    return vec4(float(h0), float(h1), float(h2), float(h3)) * (1.0 / 4294967296.0);
}

// ---------------------------------------------------------------- room
float lobe(vec3 d, vec3 l, float w) {
    return exp((dot(d, l) - 1.0) / (w * w));
}

vec3 lightDir(float azDeg, float elDeg) {
    float a = radians(azDeg), e = radians(elDeg);
    return vec3(cos(a) * cos(e), sin(a) * cos(e), sin(e));
}

// Radiance seen in world direction d. rough widens the highlights.
vec3 room(vec3 d, float rough) {
    float up = d.z;
    vec3 col = mix(vec3(0.012, 0.010, 0.008), vec3(0.13, 0.12, 0.11),
                   smoothstep(-0.4, 0.95, up));
    float w = rough;
    // ceiling lamps (warm) - a ring of them, so some always catch the eye
    vec3 warm = vec3(1.0, 0.86, 0.66);
    col += warm * 16.0 * lobe(d, lightDir(20.0, 82.0), 0.045 + w);
    col += warm * 11.0 * lobe(d, lightDir(0.0, 48.0), 0.035 + w);
    col += warm * 11.0 * lobe(d, lightDir(120.0, 52.0), 0.035 + w);
    col += warm * 11.0 * lobe(d, lightDir(240.0, 45.0), 0.035 + w);
    col += warm *  7.0 * lobe(d, lightDir(300.0, 62.0), 0.03 + w);
    col += warm *  7.0 * lobe(d, lightDir(170.0, 30.0), 0.03 + w);
    // a big daylight window (cool)
    col += vec3(0.80, 0.90, 1.00) * 1.3 * lobe(d, lightDir(70.0, 22.0), 0.33 + w);
    col += vec3(0.80, 0.90, 1.00) * 0.7 * lobe(d, lightDir(250.0, 18.0), 0.40 + w);
    return col;
}

// Soft light arriving on a surface facing n (for the white side).
vec3 irradiance(vec3 n) {
    vec3 col = mix(vec3(0.05, 0.045, 0.04), vec3(0.55, 0.52, 0.50),
                   smoothstep(-0.6, 1.0, n.z));
    col += vec3(1.0, 0.86, 0.66) * 0.35 * max(dot(n, lightDir(20.0, 82.0)), 0.0);
    col += vec3(0.80, 0.90, 1.00) * 0.55 * max(dot(n, lightDir(70.0, 22.0)), 0.0);
    return col;
}

// ---------------------------------------------------------------- shading
vec3 tonemap(vec3 x) {
    x *= 1.0;
    x = (x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14); // ACES fit
    return pow(clamp(x, 0.0, 1.0), vec3(1.0 / 2.2));
}

vec3 shadeSequin(vec2 uv, float d, bool front, float theta, float lift,
                 vec4 rn, vec2 bulge) {
    // disc normal in its own frame
    vec3 n = vec3(0.0, 0.0, 1.0);
    n.xy += uv * 0.16;                                   // gentle dome
    float rim = smoothstep(0.78, 1.0, d);
    n.xy += uv / max(d, 1e-3) * rim * 1.1;               // rolled edge
    n.xy += (rn.xy - 0.5) * 0.62;                        // each sits a bit crooked
    n.z = front ? n.z : -n.z;
    n = normalize(n);

    // flip about the vertical axis
    float c = cos(theta), s = sin(theta);
    n = vec3(n.x * c + n.z * s, n.y, -n.x * s + n.z * c);
    // lift about the top edge (bottom edge comes toward you)
    float cl = cos(lift), sl = sin(lift);
    n = vec3(n.x, n.y * cl - n.z * sl, n.y * sl + n.z * cl);
    // pillow is puffier toward the middle
    n.xy += bulge;
    n = normalize(n);
    if (n.z < 0.02) { n.z = 0.02; n = normalize(n); }

    vec3 r = reflect(vec3(0.0, 0.0, -1.0), n);
    vec3 nW = uRot * n;
    vec3 rW = uRot * r;
    float nv = clamp(n.z, 0.0, 1.0);
    float fres = pow(1.0 - nv, 5.0);

    if (front) {
        // polished gold
        vec3 f0 = vec3(1.00, 0.66, 0.20) * (0.88 + 0.20 * rn.z);
        f0 = mix(f0, vec3(1.0, 0.78, 0.40), rn.w * 0.30);
        vec3 F = f0 + (1.0 - f0) * fres;
        vec3 col = F * room(rW, 0.02 + 0.03 * rn.w);
        col += f0 * irradiance(nW) * 0.06;
        return col;
    } else {
        // pearly white
        vec3 base = vec3(0.90, 0.90, 0.88);
        vec3 tint = 0.5 + 0.5 * cos(6.2831 * (nv * 1.3 + vec3(0.0, 0.33, 0.67)));
        base = mix(base, base * (0.75 + 0.5 * tint), 0.10);
        float F = 0.05 + 0.95 * fres;
        vec3 col = base * irradiance(nW) * 1.45;
        col += F * room(rW, 0.10) * 0.70;
        col += 0.04 * room(rW, 0.05);                    // faint pearly glint
        return col;
    }
}

// ---------------------------------------------------------------- main
void main() {
    vec2 px = vec2(gl_FragCoord.x, uRes.y - gl_FragCoord.y);   // y down
    vec2 q = px + uOrigin;                                       // grid space
    float r = uDiam * 0.5;
    float sx = uPitch.x, rh = uPitch.y;

    vec2 sp = px / uRes - 0.5;
    vec2 bulge = vec2(sp.x, -sp.y) * 2.0;
    bulge = bulge * bulge * bulge * vec2(0.28, 0.20);

    vec3 acc = vec3(0.0);
    float rem = 1.0;          // light still passing through
    float occ = 1.0;          // shadow cast by the rows above

    int jmin = int(ceil((q.y - r * 1.06) / rh));
    int jmax = int(floor((q.y + r * 1.06) / rh));

    for (int k = 0; k < 5; k++) {
        int j = jmin + k;
        if (j > jmax || rem < 0.003) break;
        float o = ((j & 1) == 1) ? 0.5 * sx : 0.0;
        float fc = (q.x - o) / sx;
        int c0 = int(floor(fc + 0.5));
        int c1 = (fc > float(c0)) ? c0 + 1 : c0 - 1;
        float rowOcc = 1.0;

        for (int m = 0; m < 2; m++) {
            int cc = (m == 0) ? c0 : c1;
            ivec2 id = ivec2(cc, j);
            vec4 rn = rnd4(id);
            vec2 center = vec2(float(cc) * sx + o, float(j) * rh)
                        + (rn.zw - 0.5) * uDiam * 0.035;
            ivec2 tc = clamp(id, ivec2(0), uGrid - 1);
            vec2 st = texelFetch(uState, tc, 0).rg;
            float theta = (st.r * 1.5 - 0.25) * PI;
            float lift = st.g * 1.2 - 0.3;

            vec2 p = q - center;
            p.y = -p.y;                                   // y up inside a sequin
            float ct = cos(theta);
            float w = max(r * abs(ct), 0.6);
            float hv = r * cos(lift);
            float u = p.x / w;
            float v = (p.y - (r - hv)) / hv;
            float d = length(vec2(u, v));
            float sd = (d - 1.0) * min(w, hv);            // ~ pixel distance to edge
            float a = clamp(0.5 - sd, 0.0, 1.0);

            if (a > 0.0) {
                vec3 col = shadeSequin(vec2(u * sign(ct), v), d, ct >= 0.0,
                                       theta, lift, rn, bulge);
                // thin dark edge where it sits on the one below
                col *= mix(0.55, 1.0, smoothstep(0.0, 1.6, -sd));
                acc += rem * a * col * occ;
                rem *= (1.0 - a);
            }
            // sequins in this row shade the rows beneath them
            float sh = smoothstep(0.0, 0.20 * uDiam, sd + 0.04 * uDiam);
            rowOcc = min(rowOcc, mix(0.30, 1.0, sh));
        }
        occ *= rowOcc;
    }
    acc += rem * vec3(0.10, 0.075, 0.045) * occ;   // fabric peeking through
    fragColor = vec4(tonemap(acc), 1.0);
}
