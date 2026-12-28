/**
 * StatsPanel — live statistics computed from the current flight snapshot.
 * Shows altitude distribution, speed distribution, top origin countries,
 * ground vs airborne split, and high/low watermarks for the session.
 */
import { useEffect, useRef, useState } from 'react';

function number(value, digits = 0, suffix = '') {
  return Number.isFinite(value) ? `${Number(value).toFixed(digits)}${suffix}` : '—';
}

function mpsToKmh(mps) {
  return Number.isFinite(mps) ? mps * 3.6 : null;
}

function altitudeBand(altM, onGround) {
  if (onGround === true) return 'Ground';
  const alt = altM ?? 0;
  if (alt < 1000) return 'Low (<1 km)';
  if (alt < 6000) return 'Medium (1–6 km)';
  if (alt < 10000) return 'High (6–10 km)';
  return 'Cruise (>10 km)';
}

const BAND_COLORS = {
  'Ground':        '#a8d8a8',
  'Low (<1 km)':   '#f4d35e',
  'Medium (1–6 km)': '#78adff',
  'High (6–10 km)':  '#54e2c1',
  'Cruise (>10 km)': '#c084fc',
};

function computeStats(flights) {
  if (!flights || flights.length === 0) return null;

  let altSum = 0, altCount = 0, altMin = Infinity, altMax = -Infinity;
  let spdSum = 0, spdCount = 0, spdMax = -Infinity;
  let airborne = 0, onGround = 0, unknown = 0;
  const bandCounts = {};
  const countryCounts = {};

  for (const f of flights) {
    // Altitude
    if (Number.isFinite(f.barometricAltitude)) {
      altSum += f.barometricAltitude;
      altCount++;
      if (f.barometricAltitude < altMin) altMin = f.barometricAltitude;
      if (f.barometricAltitude > altMax) altMax = f.barometricAltitude;
    }
    // Speed
    const kmh = mpsToKmh(f.velocity);
    if (kmh !== null) {
      spdSum += kmh;
      spdCount++;
      if (kmh > spdMax) spdMax = kmh;
    }
    // Ground state
    if (f.onGround === true) onGround++;
    else if (f.onGround === false) airborne++;
    else unknown++;
    // Altitude band
    const band = altitudeBand(f.barometricAltitude, f.onGround);
    bandCounts[band] = (bandCounts[band] ?? 0) + 1;
    // Country
    if (f.originCountry) {
      countryCounts[f.originCountry] = (countryCounts[f.originCountry] ?? 0) + 1;
    }
  }

  const topCountries = Object.entries(countryCounts)
    .sort((a, b) => b[1] - a[1])
    .slice(0, 6);

  const total = flights.length;
  const bands = Object.entries(bandCounts)
    .sort((a, b) => b[1] - a[1])
    .map(([band, count]) => ({ band, count, pct: Math.round((count / total) * 100) }));

  return {
    total,
    airborne,
    onGround,
    unknown,
    altAvg: altCount > 0 ? altSum / altCount : null,
    altMin: altCount > 0 ? altMin : null,
    altMax: altCount > 0 ? altMax : null,
    spdAvg: spdCount > 0 ? spdSum / spdCount : null,
    spdMax: spdMax > -Infinity ? spdMax : null,
    bands,
    topCountries,
  };
}

export function StatsPanel({ flights }) {
  // Track session high watermarks
  const peakRef = useRef({ total: 0, airborne: 0, spdMax: null, altMax: null });
  const [peak, setPeak] = useState(peakRef.current);

  const stats = computeStats(flights);

  useEffect(() => {
    if (!stats) return;
    let changed = false;
    const next = { ...peakRef.current };
    if (stats.total > next.total) { next.total = stats.total; changed = true; }
    if (stats.airborne > next.airborne) { next.airborne = stats.airborne; changed = true; }
    if (stats.spdMax !== null && (next.spdMax === null || stats.spdMax > next.spdMax)) {
      next.spdMax = stats.spdMax; changed = true;
    }
    if (stats.altMax !== null && (next.altMax === null || stats.altMax > next.altMax)) {
      next.altMax = stats.altMax; changed = true;
    }
    if (changed) { peakRef.current = next; setPeak(next); }
  }, [stats]);

  if (!stats) {
    return (
      <section className="stats-panel">
        <div className="stats-heading">
          <div>
            <p className="eyebrow">LATEST SNAPSHOT</p>
            <h2>Aircraft breakdown</h2>
          </div>
        </div>
        <p className="stats-intro">This describes one batch of aircraft positions.</p>
        <p className="stats-empty">Waiting for first snapshot…</p>
      </section>
    );
  }

  const { total, airborne, onGround, bands, topCountries } = stats;

  return (
    <section className="stats-panel">
      <div className="stats-heading">
        <div>
          <p className="eyebrow">LATEST SNAPSHOT</p>
          <h2>Aircraft breakdown</h2>
        </div>
      </div>
      <p className="stats-intro">
        This describes one batch of aircraft positions. Peaks track this page
        visit.
      </p>

      {/* Ground / Airborne split */}
      <div className="stats-split-bar">
        <div
          className="stats-split-segment airborne"
          style={{ flex: airborne }}
          title={`Airborne: ${airborne}`}
        />
        <div
          className="stats-split-segment grounded"
          style={{ flex: onGround }}
          title={`On ground: ${onGround}`}
        />
      </div>
      <div className="stats-split-labels">
        <span><span className="split-dot airborne" />{airborne} airborne</span>
        <span><span className="split-dot grounded" />{onGround} on ground</span>
      </div>

      {/* Altitude & speed */}
      <div className="stats-metrics-row">
        <div className="stats-metric">
          <span>AVG ALTITUDE</span>
          <strong>{number(stats.altAvg ? stats.altAvg / 1000 : null, 1, ' km')}</strong>
          <small>max {number(stats.altMax ? stats.altMax / 1000 : null, 1, ' km')}</small>
        </div>
        <div className="stats-metric">
          <span>AVG SPEED</span>
          <strong>{number(stats.spdAvg, 0, ' km/h')}</strong>
          <small>max {number(stats.spdMax, 0, ' km/h')}</small>
        </div>
        <div className="stats-metric peak">
          <span>SESSION PEAK</span>
          <strong>{peak.total.toLocaleString()}</strong>
          <small>aircraft total</small>
        </div>
      </div>

      {/* Altitude band breakdown */}
      <p className="stats-section-label">ALTITUDE BANDS</p>
      <div className="stats-bands">
        {bands.map(({ band, count, pct }) => (
          <div key={band} className="stats-band-row">
            <span className="band-name" style={{ color: BAND_COLORS[band] ?? '#54e2c1' }}>{band}</span>
            <div className="band-bar-wrap">
              <div className="band-bar" style={{ width: `${pct}%`, background: BAND_COLORS[band] ?? '#54e2c1' }} />
            </div>
            <span className="band-count">{count}</span>
          </div>
        ))}
      </div>

      {/* Top countries */}
      {topCountries.length > 0 && (
        <>
          <p className="stats-section-label">COUNTRY BY AIRCRAFT REGISTRATION</p>
          <ol className="stats-countries">
            {topCountries.map(([country, count]) => (
              <li key={country}>
                <span>{country}</span>
                <strong>{count}</strong>
              </li>
            ))}
          </ol>
        </>
      )}
    </section>
  );
}
