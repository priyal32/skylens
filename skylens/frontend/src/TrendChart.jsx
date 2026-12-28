/**
 * TrendChart — 24-hour traffic trend bar chart.
 * Fetches /analytics/trend and renders a compact SVG sparkline-style bar chart.
 * Only renders when the analytics endpoint responds; hides itself cleanly otherwise.
 */
import { useEffect, useState } from 'react';

function formatHour(hourKey) {
  // hourKey looks like "2024-03-15T14:00Z"
  if (!hourKey) return '';
  const match = hourKey.match(/T(\d{2}):/);
  return match ? `${match[1]}:00` : hourKey.slice(11, 16);
}

export function TrendChart({ hours = 24 }) {
  const [points, setPoints] = useState([]);
  const [status, setStatus] = useState('loading'); // loading | ready | unavailable

  useEffect(() => {
    let active = true;
    setStatus('loading');
    fetch(`/analytics/trend?hours=${hours}`)
      .then((r) => {
        if (r.status === 404 || r.status === 503) throw new Error('unavailable');
        if (!r.ok) throw new Error('error');
        return r.json();
      })
      .then((data) => {
        if (!active) return;
        const nonEmpty = data.filter((p) => p.avgFlights > 0 || p.snapshotCount > 0);
        if (nonEmpty.length === 0) { setStatus('unavailable'); return; }
        setPoints(data);
        setStatus('ready');
      })
      .catch(() => { if (active) setStatus('unavailable'); });
    return () => { active = false; };
  }, [hours]);

  if (status === 'unavailable' || status === 'loading') return null;

  const maxVal = Math.max(...points.map((p) => p.avgFlights), 1);
  const chartH = 48;
  const barW = Math.max(1, Math.floor(220 / points.length) - 1);
  const totalW = points.length * (barW + 1);

  // Find peak bar
  const peakIdx = points.reduce((best, p, i) => p.avgFlights > points[best].avgFlights ? i : best, 0);

  return (
    <div className="trend-chart">
      <p className="stats-section-label">24H TRAFFIC TREND</p>
      <svg
        width="100%"
        viewBox={`0 0 ${totalW} ${chartH + 14}`}
        className="trend-svg"
        aria-label="24-hour traffic trend chart"
      >
        {points.map((p, i) => {
          const h = p.avgFlights > 0 ? Math.max(2, Math.round((p.avgFlights / maxVal) * chartH)) : 1;
          const x = i * (barW + 1);
          const y = chartH - h;
          const isPeak = i === peakIdx && p.avgFlights > 0;
          return (
            <g key={p.hourKey}>
              <rect
                x={x} y={y} width={barW} height={h}
                fill={isPeak ? '#c084fc' : p.avgFlights > 0 ? '#54e2c1' : '#1e3242'}
                opacity={p.avgFlights > 0 ? 0.85 : 0.3}
                rx={1}
              >
                <title>{formatHour(p.hourKey)} · {p.avgFlights.toLocaleString()} avg aircraft ({p.snapshotCount} snapshots)</title>
              </rect>
              {/* Hour label — show every 4th */}
              {i % 4 === 0 && (
                <text
                  x={x + barW / 2} y={chartH + 11}
                  textAnchor="middle"
                  fontSize="7"
                  fill="#4a6878"
                >
                  {formatHour(p.hourKey)}
                </text>
              )}
            </g>
          );
        })}
      </svg>
      <div className="trend-legend">
        <span><span style={{ color: '#54e2c1' }}>■</span> avg aircraft/snapshot</span>
        <span><span style={{ color: '#c084fc' }}>■</span> peak hour</span>
      </div>
    </div>
  );
}
