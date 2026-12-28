/**
 * AlertHistoryPanel — rolling log of zone-entry events for the current session.
 * Receives alerts via the onAlert callback from App and keeps the last 50.
 */
import { useState } from 'react';

function number(value, digits = 0, suffix = '') {
  return Number.isFinite(value) ? `${Number(value).toFixed(digits)}${suffix}` : '—';
}

function timeAgo(isoString) {
  if (!isoString) return '';
  const diff = Math.floor((Date.now() - new Date(isoString).getTime()) / 1000);
  if (diff < 60) return `${diff}s ago`;
  if (diff < 3600) return `${Math.floor(diff / 60)}m ago`;
  return `${Math.floor(diff / 3600)}h ago`;
}

export function AlertHistoryPanel({ alerts, onClear }) {
  const [expanded, setExpanded] = useState(true);

  return (
    <section className="alert-history-panel">
      <div className="alert-history-heading">
        <div>
          <p className="eyebrow">THIS BROWSER SESSION</p>
          <h2>
            Alert history
            {alerts.length > 0 && (
              <span className="count-badge alert-badge">{alerts.length}</span>
            )}
          </h2>
        </div>
        <div className="alert-history-actions">
          {alerts.length > 0 && (
            <button className="alert-clear-btn" onClick={onClear} title="Clear history">
              Clear
            </button>
          )}
          <button
            className="refresh-button"
            onClick={() => setExpanded((v) => !v)}
            title={expanded ? 'Collapse' : 'Expand'}
          >
            {expanded ? '▲' : '▼'}
          </button>
        </div>
      </div>

      {expanded && (
        <>
          {alerts.length === 0 ? (
            <p className="alert-history-empty">
              No aircraft have entered the watch zone this session.
            </p>
          ) : (
            <ul className="alert-history-list">
              {alerts.map((alert) => (
                <li key={alert.alertId} className="alert-history-item">
                  <span className="alert-history-icon">↗</span>
                  <div className="alert-history-body">
                    <strong>
                      {alert.callsign?.trim() || alert.icao24 || 'Unknown'}
                    </strong>
                    <span>{alert.icao24}</span>
                    <small>
                      {number(alert.distanceKm, 1)} km from center ·{' '}
                      {timeAgo(alert.occurredAt)}
                    </small>
                  </div>
                  <span className="alert-history-time">
                    {alert.occurredAt
                      ? new Date(alert.occurredAt).toLocaleTimeString([], {
                          hour: '2-digit',
                          minute: '2-digit',
                          second: '2-digit',
                        })
                      : ''}
                  </span>
                </li>
              ))}
            </ul>
          )}
        </>
      )}
    </section>
  );
}
