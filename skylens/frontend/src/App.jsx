import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Circle, MapContainer, Marker, TileLayer, Tooltip, useMap } from 'react-leaflet';
import L from 'leaflet';

const DEFAULT_ZONE = { latitude: 40.7128, longitude: -74.006, radiusKm: 50 };
const MAX_RETRY_MS = 30000;
const CARTO_API_KEY = import.meta.env.VITE_CARTO_API_KEY?.trim();
const CARTO_TILE_URL = `https://basemaps.cartocdn.com/rastertiles/voyager/{z}/{x}/{y}.png${CARTO_API_KEY ? `?key=${encodeURIComponent(CARTO_API_KEY)}` : ''}`;

function number(value, digits = 0, suffix = '') {
  return Number.isFinite(value) ? `${Number(value).toFixed(digits)}${suffix}` : '—';
}

function convert(value, factor) {
  return Number.isFinite(value) ? value * factor : null;
}

function timeLabel(value) {
  if (!value) return 'Waiting for first update';
  return new Date(value).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' });
}

function positionTimeLabel(value) {
  return Number.isFinite(value) ? new Date(value * 1000).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' }) : 'Not reported';
}

function compassDirection(degrees) {
  if (!Number.isFinite(degrees)) return '—';
  return ['N', 'NNE', 'NE', 'ENE', 'E', 'ESE', 'SE', 'SSE', 'S', 'SSW', 'SW', 'WSW', 'W', 'WNW', 'NW', 'NNW'][Math.round(degrees / 22.5) % 16];
}

function distanceFromZoneKm(flight, zone) {
  const toRadians = (degrees) => degrees * Math.PI / 180;
  const latitudeDelta = toRadians(flight.latitude - zone.latitude);
  const longitudeDelta = toRadians(flight.longitude - zone.longitude);
  const startLatitude = toRadians(zone.latitude);
  const endLatitude = toRadians(flight.latitude);
  const haversine = Math.sin(latitudeDelta / 2) ** 2
    + Math.cos(startLatitude) * Math.cos(endLatitude) * Math.sin(longitudeDelta / 2) ** 2;
  return 6371 * 2 * Math.atan2(Math.sqrt(haversine), Math.sqrt(1 - haversine));
}

function createPlaneIcon(heading = 0, selected = false) {
  return L.divIcon({
    className: 'plane-icon-wrap',
    html: `<span class="plane-icon${selected ? ' is-selected' : ''}" style="--heading:${Number(heading) || 0}deg">✈</span>`,
    iconSize: [32, 32],
    iconAnchor: [16, 16],
  });
}

function Recenter({ center, zoom, pulse }) {
  const map = useMap();
  useEffect(() => {
    if (center?.length === 2 && center.every(Number.isFinite)) map.flyTo(center, zoom, { duration: 0.8 });
  }, [center, map, pulse, zoom]);
  return null;
}

function App() {
  const [connection, setConnection] = useState('connecting');
  const [retry, setRetry] = useState(0);
  const [recenter, setRecenter] = useState(0);
  const [update, setUpdate] = useState(null);
  const [zone, setZone] = useState(DEFAULT_ZONE);
  const [zoneForm, setZoneForm] = useState({ latitude: String(DEFAULT_ZONE.latitude), longitude: String(DEFAULT_ZONE.longitude), radiusKm: String(DEFAULT_ZONE.radiusKm) });
  const [zoneEditorOpen, setZoneEditorOpen] = useState(false);
  const [zoneSaving, setZoneSaving] = useState(false);
  const [zoneError, setZoneError] = useState('');
  const [selected, setSelected] = useState(null);
  const [routeDetails, setRouteDetails] = useState(null);
  const [routeLoading, setRouteLoading] = useState(false);
  const [query, setQuery] = useState('');
  const [nearbyOnly, setNearbyOnly] = useState(true);
  const [publishState, setPublishState] = useState('idle');
  const [publishError, setPublishError] = useState('');
  const [zoneAlerts, setZoneAlerts] = useState([]);
  const retryCount = useRef(0);
  const socketRef = useRef(null);
  const retryTimer = useRef(null);
  const searchRef = useRef(null);
  const seenZoneAlertIds = useRef(new Set());

  useEffect(() => {
    let active = true;
    fetch('/realtime/watch-zone')
      .then((response) => response.ok ? response.json() : Promise.reject(new Error('Could not load the watch zone.')))
      .then((currentZone) => {
        if (active) setZone(currentZone);
      })
      .catch(() => {});
    return () => { active = false; };
  }, []);

  const flights = update?.flights ?? [];
  const nearbyFlights = update?.nearbyFlights ?? [];
  const visibleFlights = useMemo(
    () => nearbyOnly ? nearbyFlights.map((item) => item.flight) : flights,
    [nearbyOnly, nearbyFlights, flights],
  );
  const filteredFlights = useMemo(() => {
    const search = query.trim().toLowerCase();
    if (!search) return visibleFlights;
    return visibleFlights.filter((flight) =>
      [flight.callsign, flight.icao24, flight.originCountry].some((value) => value?.toLowerCase().includes(search)),
    );
  }, [query, visibleFlights]);
  const center = useMemo(
    () => [zone.latitude ?? DEFAULT_ZONE.latitude, zone.longitude ?? DEFAULT_ZONE.longitude],
    [zone.latitude, zone.longitude],
  );

  const connect = useCallback(() => {
    if (retryTimer.current) clearTimeout(retryTimer.current);
    const previousSocket = socketRef.current;
    socketRef.current = null;
    previousSocket?.close();
    setConnection('connecting');
    const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
    const socket = new WebSocket(`${protocol}//${window.location.host}/ws/flights`);
    socketRef.current = socket;

    socket.onopen = () => {
      if (socketRef.current !== socket) return;
      retryCount.current = 0;
      setConnection('connected');
    };
    socket.onmessage = (event) => {
      if (socketRef.current !== socket) return;
      try {
        const message = JSON.parse(event.data);
        if (message.type === 'flight-snapshot') {
          setUpdate(message);
          setPublishError('');
        } else if (message.type === 'zone-entry' && typeof message.alertId === 'string') {
          if (seenZoneAlertIds.current.has(message.alertId)) return;
          seenZoneAlertIds.current.add(message.alertId);
          if (seenZoneAlertIds.current.size > 500) {
            const oldestAlertId = seenZoneAlertIds.current.values().next().value;
            seenZoneAlertIds.current.delete(oldestAlertId);
          }
          setZoneAlerts((alerts) => [message, ...alerts.filter((alert) => alert.alertId !== message.alertId)].slice(0, 3));
        }
      } catch {
        setPublishError('Received an unreadable update from the flight stream.');
      }
    };
    socket.onerror = () => {
      if (socketRef.current === socket) setConnection('error');
    };
    socket.onclose = () => {
      if (socketRef.current !== socket) return;
      socketRef.current = null;
      setConnection((current) => current === 'error' ? 'error' : 'disconnected');
      retryCount.current += 1;
      const delay = Math.min(1000 * 2 ** (retryCount.current - 1), MAX_RETRY_MS);
      retryTimer.current = setTimeout(connect, delay);
    };
  }, []);

  useEffect(() => {
    connect();
    return () => {
      if (retryTimer.current) clearTimeout(retryTimer.current);
      const socket = socketRef.current;
      socketRef.current = null;
      socket?.close();
    };
  }, [connect, retry]);

  useEffect(() => {
    function handleSearchShortcut(event) {
      const target = event.target;
      if (event.key === '/' && target instanceof HTMLElement && !['INPUT', 'TEXTAREA'].includes(target.tagName)) {
        event.preventDefault();
        searchRef.current?.focus();
      } else if (event.key === 'Escape' && target === searchRef.current) {
        setQuery('');
        searchRef.current?.blur();
      }
    }
    window.addEventListener('keydown', handleSearchShortcut);
    return () => window.removeEventListener('keydown', handleSearchShortcut);
  }, []);

  async function publishSnapshot() {
    setPublishState('publishing');
    setPublishError('');
    try {
      const response = await fetch('/flights/publish', { method: 'POST' });
      if (!response.ok) {
        const detail = await response.text();
        throw new Error(detail || `Request failed (${response.status})`);
      }
      setPublishState('sent');
      window.setTimeout(() => setPublishState('idle'), 2500);
    } catch (error) {
      setPublishState('idle');
      setPublishError(error instanceof Error ? error.message : 'Could not request a flight snapshot.');
    }
  }

  async function saveWatchZone(event) {
    event.preventDefault();
    setZoneSaving(true);
    setZoneError('');
    try {
      const response = await fetch('/realtime/watch-zone', {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          latitude: Number(zoneForm.latitude),
          longitude: Number(zoneForm.longitude),
          radiusKm: Number(zoneForm.radiusKm),
        }),
      });
      if (!response.ok) {
        const contentType = response.headers.get('content-type') ?? '';
        const body = contentType.includes('json') ? await response.json() : await response.text();
        throw new Error(typeof body === 'string' ? body : body.detail ?? body.message ?? `Could not save watch zone (${response.status})`);
      }
      setZone(await response.json());
      setZoneEditorOpen(false);
    } catch (error) {
      setZoneError(error instanceof Error ? error.message : 'Could not save this watch zone.');
    } finally {
      setZoneSaving(false);
    }
  }

  function openZoneEditor() {
    setZoneForm({ latitude: String(zone.latitude), longitude: String(zone.longitude), radiusKm: String(zone.radiusKm) });
    setZoneError('');
    setZoneEditorOpen((open) => !open);
  }

  const selectedFlight = filteredFlights.find((flight) => flight.icao24 === selected) ?? flights.find((flight) => flight.icao24 === selected);
  const selectedCallsign = selectedFlight?.callsign?.trim() ?? '';

  useEffect(() => {
    if (!selected || !selectedFlight) {
      setRouteDetails(null);
      setRouteLoading(false);
      return undefined;
    }
    if (!selectedCallsign) {
      setRouteDetails({ status: 'invalid_callsign' });
      setRouteLoading(false);
      return undefined;
    }
    let active = true;
    setRouteDetails(null);
    setRouteLoading(true);
    fetch(`/flights/${encodeURIComponent(selectedFlight.icao24)}/route?callsign=${encodeURIComponent(selectedCallsign)}`)
      .then((response) => response.ok ? response.json() : Promise.reject(new Error(`Route lookup failed (${response.status})`)))
      .then((details) => { if (active) setRouteDetails(details); })
      .catch(() => { if (active) setRouteDetails({ status: 'provider_error' }); })
      .finally(() => { if (active) setRouteLoading(false); });
    return () => { active = false; };
  }, [selected, selectedCallsign, Boolean(selectedFlight)]);
  const connected = connection === 'connected';
  const connectionText = {
    connected: 'Live connection', connecting: 'Connecting', disconnected: 'Reconnecting', error: 'Connection issue',
  }[connection];

  return (
    <main className="app-shell">
      <header className="topbar">
        <a className="brand" href="#" aria-label="SkyLens home">
          <span className="brand-mark"><span /></span>
          <span className="brand-name">SKY<span>LENS</span></span>
        </a>
        <div className="topbar-context"><span className="context-dot" /> AIRSPACE MONITOR <span className="context-divider">/</span> ACTIVE WATCH ZONE</div>
        <div className={`connection-state ${connected ? 'online' : ''}`} aria-live="polite">
          <span className="connection-pulse" />
          <span>{connectionText}</span>
          <button className="icon-button reconnect-button" title="Reconnect now" onClick={() => setRetry((value) => value + 1)}>↻</button>
        </div>
      </header>

      <section className="workspace">
        <div className="map-column">
          <div className="map-heading">
            <div><p className="eyebrow">LIVE FLIGHT TRACKING</p><h1>Air traffic <span>around you.</span></h1></div>
            <div className="last-update"><span className="last-update-label">LAST UPDATE</span><strong>{timeLabel(update?.receivedAt)}</strong></div>
          </div>
          <div className="map-frame">
            {!connected && (
              <div className="map-notice" role="status">
                <span className="notice-symbol">⌁</span>
                <div><strong>{connection === 'connecting' ? 'Connecting to flight stream' : 'Flight stream disconnected'}</strong><span>{connection === 'connecting' ? 'The map will update as soon as the backend is available.' : 'Trying to reconnect automatically.'}</span></div>
              </div>
            )}
            <MapContainer center={center} zoom={8} scrollWheelZoom className="flight-map">
              <Recenter center={center} zoom={8} pulse={recenter} />
              <TileLayer
                attribution='&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> &copy; <a href="https://carto.com/attributions">CARTO</a>'
                url={CARTO_TILE_URL}
              />
              <Circle center={center} radius={(zone.radiusKm ?? DEFAULT_ZONE.radiusKm) * 1000} pathOptions={{ color: '#54e2c1', weight: 1, opacity: 0.65, fillColor: '#54e2c1', fillOpacity: 0.055, dashArray: '7 8' }} />
              {filteredFlights.map((flight) => (
                <Marker
                  key={flight.icao24}
                  position={[flight.latitude, flight.longitude]}
                  icon={createPlaneIcon(flight.heading, selected === flight.icao24)}
                  eventHandlers={{ click: () => setSelected(flight.icao24) }}
                >
                  <Tooltip direction="top" offset={[0, -8]}>{flight.callsign?.trim() || flight.icao24}</Tooltip>
                </Marker>
              ))}
            </MapContainer>
            <div className="map-legend"><span><i className="legend-plane">✈</i> AIRCRAFT</span><span><i className="legend-zone" /> WATCH ZONE</span></div>
            <button className="map-recenter" onClick={() => setRecenter((value) => value + 1)} title="Center on watch zone">◎ <span>Watch zone</span></button>
            <div className="map-attribution-note">POSITIONS UPDATED FROM OPENSKY</div>
          </div>
          <div className="stat-strip">
            <Metric label="In watch zone" value={update?.nearbyFlightCount ?? 0} unit="AIRCRAFT" icon="⌖" />
            <Metric label="Tracked in snapshot" value={update?.normalizedFlightCount ?? 0} unit="POSITIONED" icon="✈" />
            <Metric label="Snapshots received" value={update?.snapshotsConsumed ?? 0} unit="TOTAL" icon="◷" />
            <Metric label="Watch radius" value={number(zone.radiusKm, 0)} unit="KILOMETERS" icon="◎" />
          </div>
        </div>

        <div className="side-column">
        <aside className="flight-panel">
          <div className="panel-topline"><div><p className="eyebrow">LOCAL TRAFFIC</p><h2>{nearbyOnly ? 'Nearby aircraft' : 'All aircraft'} <span className="count-badge">{filteredFlights.length}</span></h2></div><div className="panel-actions"><button className="zone-edit-button" onClick={openZoneEditor}>{zoneEditorOpen ? 'Close zone' : 'Edit zone'}</button><button className="refresh-button" title="Request a fresh snapshot" disabled={publishState === 'publishing'} onClick={publishSnapshot}>{publishState === 'publishing' ? '…' : '↻'}</button></div></div>
          {zoneEditorOpen && <form className="zone-editor" onSubmit={saveWatchZone}>
            <div className="zone-editor-heading"><strong>Watch zone settings</strong><span>Applies to upcoming flight updates</span></div>
            <div className="zone-fields">
              <label>LATITUDE<input type="number" required min="-90" max="90" step="any" value={zoneForm.latitude} onChange={(event) => setZoneForm((form) => ({ ...form, latitude: event.target.value }))} /></label>
              <label>LONGITUDE<input type="number" required min="-180" max="180" step="any" value={zoneForm.longitude} onChange={(event) => setZoneForm((form) => ({ ...form, longitude: event.target.value }))} /></label>
              <label className="radius-field">RADIUS · KM<input type="number" required min="0.1" max="1000" step="any" value={zoneForm.radiusKm} onChange={(event) => setZoneForm((form) => ({ ...form, radiusKm: event.target.value }))} /></label>
            </div>
            {zoneError && <p className="zone-error" role="alert">{zoneError}</p>}
            <button className="save-zone-button" type="submit" disabled={zoneSaving}>{zoneSaving ? 'Saving…' : 'Save watch zone'}</button>
          </form>}
          <label className="search-box"><span>⌕</span><input ref={searchRef} value={query} onChange={(event) => setQuery(event.target.value)} placeholder="Search callsign or country" /><kbd>/</kbd></label>
          <div className="filter-row"><button className={nearbyOnly ? 'filter-chip active' : 'filter-chip'} onClick={() => setNearbyOnly(true)}>In watch zone</button><button className={!nearbyOnly ? 'filter-chip active' : 'filter-chip'} onClick={() => setNearbyOnly(false)}>All on map</button></div>
          <div className="flight-list" aria-live="polite">
            {filteredFlights.length === 0 ? (
              <div className="empty-state"><span>⌁</span><strong>{update ? 'No aircraft found' : connected ? 'Waiting for air traffic' : 'No live feed yet'}</strong><p>{update ? 'Try another search or switch to all aircraft.' : 'Connect to Kafka and publish a snapshot to see aircraft here.'}</p>{!update && <button className="empty-action" onClick={publishSnapshot} disabled={publishState === 'publishing'}>{publishState === 'publishing' ? 'Requesting…' : 'Request snapshot'}</button>}</div>
            ) : filteredFlights.map((flight) => {
              const nearby = nearbyFlights.find((item) => item.flight.icao24 === flight.icao24);
              return (
                <button key={flight.icao24} className={`flight-card ${selected === flight.icao24 ? 'selected' : ''}`} onClick={() => setSelected(flight.icao24)}>
                  <span className="flight-card-icon" style={{ '--heading': `${Number(flight.heading) || 0}deg` }}>✈</span>
                  <span className="flight-main"><strong>{flight.callsign?.trim() || flight.icao24}</strong><span>{flight.originCountry || 'Unknown origin'}</span></span>
                  <span className="flight-distance">{nearby ? `${number(nearby.distanceKm, 1)} km` : `${number(flight.barometricAltitude / 1000, 1)} km`}</span>
                  <span className="flight-card-meta">{nearby ? 'FROM ZONE' : 'ALTITUDE'}</span>
                </button>
              );
            })}
          </div>

          {selectedFlight && <div className="detail-card">
            <div className="detail-heading"><div><p className="eyebrow">AIRCRAFT DETAIL</p><strong>{selectedFlight.callsign?.trim() || selectedFlight.icao24}</strong></div><button className="close-detail" onClick={() => setSelected(null)} aria-label="Close aircraft details">×</button></div>
            <div className="route-unavailable">
              <span>FLIGHT ROUTE</span>
              {routeLoading ? <strong>Looking up {selectedCallsign || 'flight'}…</strong> : ['matched', 'uncertain'].includes(routeDetails?.status) ? <>
                <strong>{routeDetails.originCode || 'Origin unknown'} → {routeDetails.destinationCode || 'Destination unknown'}</strong>
                <p>{[routeDetails.originCity || routeDetails.originName, routeDetails.destinationCity || routeDetails.destinationName].filter(Boolean).join(' → ') || 'Airport names unavailable'}{routeDetails.airline ? ` · ${routeDetails.airline}` : ''}</p>
                <small>{routeDetails.status === 'uncertain' ? 'Route is an uncertain match for this position. ' : ''}Route data: <a href="https://www.adsbdb.com/" target="_blank" rel="noreferrer">{routeDetails.provider}</a>. Callsign routes are community data and may be missing or out of date.</small>
              </> : <>
                <strong>{routeDetails?.status === 'not_found' ? 'No route found for this callsign' : routeDetails?.status === 'provider_error' ? 'Route lookup is temporarily unavailable' : routeDetails?.status === 'not_in_latest_snapshot' ? 'This callsign is no longer in the latest snapshot' : routeDetails?.status === 'invalid_callsign' ? 'This aircraft has no usable callsign' : 'No route match for this callsign'}</strong>
                <p>OpenSky reports the aircraft callsign. SkyLens checks ADSBDB’s route database for a match.</p>
              </>}
            </div>
            <div className="detail-grid">
              <Detail label="ICAO24" value={selectedFlight.icao24 || 'Unknown'} />
              <Detail label="COUNTRY · INFERRED" value={selectedFlight.originCountry || 'Unknown'} />
              <Detail label="CURRENT POSITION" value={`${number(selectedFlight.latitude, 4)}, ${number(selectedFlight.longitude, 4)}`} />
              <Detail label="FROM ZONE CENTER" value={`${number(distanceFromZoneKm(selectedFlight, zone), 1)} km`} />
              <Detail label="BARO ALTITUDE" value={`${number(selectedFlight.barometricAltitude, 0, ' m')} / ${number(convert(selectedFlight.barometricAltitude, 3.28084), 0, ' ft')}`} />
              <Detail label="GEO ALTITUDE" value={`${number(selectedFlight.geometricAltitude, 0, ' m')} / ${number(convert(selectedFlight.geometricAltitude, 3.28084), 0, ' ft')}`} />
              <Detail label="GROUND SPEED" value={`${number(convert(selectedFlight.velocity, 3.6), 0, ' km/h')} / ${number(selectedFlight.velocity, 1, ' m/s')}`} />
              <Detail label="TRACK" value={`${number(selectedFlight.heading, 0, '°')} ${compassDirection(selectedFlight.heading)}`} />
              <Detail label="VERTICAL RATE" value={number(selectedFlight.verticalRate, 1, ' m/s')} />
              <Detail label="ON GROUND" value={selectedFlight.onGround == null ? 'Unknown' : selectedFlight.onGround ? 'Yes' : 'No'} />
              <Detail label="SQUAWK" value={selectedFlight.squawk || 'Not reported'} />
              <Detail label="POSITION SOURCE" value={positionSourceName(selectedFlight.positionSource)} />
              <Detail label="LAST POSITION" value={positionTimeLabel(selectedFlight.positionUpdatedAt)} />
              <Detail label="LAST CONTACT" value={positionTimeLabel(selectedFlight.observedAt)} />
            </div>
          </div>}

          <div className="panel-footer"><span className={`footer-dot ${connected ? 'active' : ''}`} />{connected ? 'Receiving live updates' : 'Waiting for backend'}<span className="footer-time">{timeLabel(update?.receivedAt)}</span></div>
        </aside>
        <InsightsPanel />
        </div>
      </section>
      {zoneAlerts.length > 0 && <div className="zone-alert-stack" aria-live="polite" aria-label="Watch zone alerts">
        {zoneAlerts.map((alert) => <div className="zone-entry-alert" key={alert.alertId} role="status">
          <span className="zone-alert-icon">↗</span>
          <div className="zone-alert-copy">
            <strong>AIRCRAFT ENTERED WATCH ZONE</strong>
            <span>{alert.callsign?.trim() || alert.icao24 || 'Unknown aircraft'} · {alert.icao24 || 'No ICAO24'}</span>
            <small>{number(alert.distanceKm, 1)} km from zone center</small>
          </div>
          <button onClick={() => setZoneAlerts((alerts) => alerts.filter((item) => item.alertId !== alert.alertId))} aria-label="Dismiss watch zone alert">×</button>
        </div>)}
      </div>}
      {publishError && <div className="toast-error" role="alert"><span>!</span>{publishError}<button onClick={() => setPublishError('')} aria-label="Dismiss">×</button></div>}
      {publishState === 'sent' && <div className="toast-success" role="status">Snapshot request sent</div>}
    </main>
  );
}

function InsightsPanel() {
  const [state, setState] = useState({ status: 'loading', summary: null, busyTimes: [], anomalies: [], error: '' });
  const [refreshToken, setRefreshToken] = useState(0);

  useEffect(() => {
    let active = true;
    setState((current) => ({ ...current, status: current.summary ? 'refreshing' : 'loading', error: '' }));
    Promise.all([
      fetch('/insights/summary'),
      fetch('/insights/busy-times?limit=8'),
      fetch('/insights/anomalies?limit=8'),
    ]).then(async ([summaryResponse, busyResponse, anomalyResponse]) => {
      const response = [summaryResponse, busyResponse, anomalyResponse].find((item) => !item.ok);
      if (response) throw new Error(response.status === 404 ? 'Enable Insights and configure the analytics results table to view saved traffic summaries.' : `Insights request failed (${response.status}).`);
      const [summary, busyTimes, anomalies] = await Promise.all([
        summaryResponse.json(), busyResponse.json(), anomalyResponse.json(),
      ]);
      if (active) setState({ status: 'ready', summary, busyTimes, anomalies, error: '' });
    }).catch((error) => {
      if (active) setState((current) => ({ ...current, status: 'error', error: error instanceof Error ? error.message : 'Insights are unavailable.' }));
    });
    return () => { active = false; };
  }, [refreshToken]);

  const summary = state.summary;
  return (
    <section className="insights-panel" aria-labelledby="insights-title">
      <div className="insights-heading">
        <div><p className="eyebrow">TRAFFIC HISTORY</p><h2 id="insights-title">Insights</h2></div>
        <button className="refresh-button" type="button" title="Refresh insights" onClick={() => setRefreshToken((value) => value + 1)} disabled={state.status === 'loading' || state.status === 'refreshing'}>↻</button>
      </div>
      {state.error ? <p className="insights-message" role="status">{state.error}</p> : !summary?.available ? <p className="insights-message">{state.status === 'loading' || state.status === 'refreshing' ? 'Loading saved summaries…' : 'No hourly summaries have been stored yet.'}</p> : <>
        <div className="insights-metrics">
          <div><span>AVG OBSERVED</span><strong>{Math.round(summary.averageObservedFlights).toLocaleString()}</strong></div>
          <div><span>PEAK OBSERVED</span><strong>{summary.peakObservedFlights.toLocaleString()}</strong></div>
          <div><span>SNAPSHOTS</span><strong>{summary.snapshotCount.toLocaleString()}</strong></div>
        </div>
        <p className="insights-hour">Latest completed hour · {summary.latestHourKey}</p>
        {summary.latestHourHadHighTraffic && <div className="insights-flag">High traffic crossed the configured threshold in this hour.</div>}
        <div className="insights-section-title">BUSIEST RECENT HOURS</div>
        {state.busyTimes.length ? <ol className="insights-list">{state.busyTimes.map((hour) => <li key={hour.hourKey}><span>{hour.hourKey}</span><strong>{Math.round(hour.peakObservedFlights).toLocaleString()} peak</strong></li>)}</ol> : <p className="insights-empty">No hourly records yet.</p>}
        <div className="insights-section-title">RECENT TRAFFIC FLAGS</div>
        {state.anomalies.length ? <ul className="insights-list">{state.anomalies.slice(0, 4).map((item) => <li key={`${item.eventType}-${item.occurredAt}`}><span>{item.eventType === 'HIGH_TRAFFIC' ? 'High traffic' : 'Unusual flight'} · {item.hourKey}</span><strong>{item.flightCount.toLocaleString()}</strong></li>)}</ul> : <p className="insights-empty">No flagged traffic records.</p>}
        <p className="insights-footnote">Traffic counts describe observed snapshots. Callsign prefixes are approximate groupings.</p>
      </>}
    </section>
  );
}

function Metric({ label, value, unit, icon }) {
  return <div className="metric-card"><span className="metric-icon">{icon}</span><div><span className="metric-label">{label}</span><strong>{value}</strong><span className="metric-unit">{unit}</span></div></div>;
}

function Detail({ label, value }) {
  return <div className="detail-item"><span>{label}</span><strong>{value}</strong></div>;
}

function positionSourceName(source) {
  return ({ 0: 'ADS-B', 1: 'ASTERIX', 2: 'MLAT', 3: 'FLARM' })[source] ?? 'Not reported';
}

export default App;
