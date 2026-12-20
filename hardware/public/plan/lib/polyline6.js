// Encoded polylines with 6 decimals (Valhalla's format, the same as maps.ts decodePolyline / encodePolyline).
// Points are {lat, lon}. Pure, no browser APIs, so the tests can import it.

/** Decodes a polyline into points. Returns [] for a broken string instead of throwing. */
export function decode(s, precision = 6) {
  if (typeof s !== "string" || !s) return [];
  const f = 10 ** precision;
  const out = [];
  let i = 0;
  let lat = 0;
  let lon = 0;
  const next = () => {
    let shift = 0;
    let result = 0;
    let b;
    do {
      if (i >= s.length) throw new Error("polyline");
      b = s.charCodeAt(i++) - 63;
      if (b < 0 || b > 63) throw new Error("polyline");
      result |= (b & 0x1f) << shift;
      shift += 5;
      if (shift > 35) throw new Error("polyline");
    } while (b >= 0x20);
    return result & 1 ? ~(result >> 1) : result >> 1;
  };
  try {
    while (i < s.length) {
      lat += next();
      lon += next();
      out.push({ lat: lat / f, lon: lon / f });
    }
  } catch {
    return [];
  }
  return out;
}

/** Encodes points into a polyline. */
export function encode(points, precision = 6) {
  const f = 10 ** precision;
  let out = "";
  let pLat = 0;
  let pLon = 0;
  const put = (v) => {
    let x = v < 0 ? ~(v << 1) : v << 1;
    while (x >= 0x20) {
      out += String.fromCharCode((0x20 | (x & 0x1f)) + 63);
      x >>= 5;
    }
    out += String.fromCharCode(x + 63);
  };
  for (const p of points) {
    const lat = Math.round(p.lat * f);
    const lon = Math.round(p.lon * f);
    put(lat - pLat);
    put(lon - pLon);
    pLat = lat;
    pLon = lon;
  }
  return out;
}
