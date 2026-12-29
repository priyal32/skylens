import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Map as MapLibreMap, Marker, NavigationControl, Popup, setWorkerUrl } from "maplibre-gl";
import mapLibreWorkerUrl from "maplibre-gl/dist/maplibre-gl-worker.mjs?worker&url";
import "maplibre-gl/dist/maplibre-gl.css";
import { useProfiles } from "./useProfiles.js";
import { StatsPanel } from "./StatsPanel.jsx";
import { AlertHistoryPanel } from "./AlertHistoryPanel.jsx";
import { TrendChart } from "./TrendChart.jsx";

setWorkerUrl(mapLibreWorkerUrl);

const DEFAULT_ZONE = { latitude: 40.7128, longitude: -74.006, radiusKm: 50 };
const MAX_RETRY_MS = 30000;
const OPENFREEMAP_STYLE = {
  light: "https://tiles.openfreemap.org/styles/positron",
  dark: "https://tiles.openfreemap.org/styles/dark",
};
const ADDRESS_SEARCH_URL = "https://photon.komoot.io/api/";
const POSTAL_LOOKUP_URL = "https://api.zippopotam.us/us/";

// ─── Utility helpers ───────────────────────────────────────────────────────────

function number(value, digits = 0, suffix = "") {
  return Number.isFinite(value)
    ? `${Number(value).toFixed(digits)}${suffix}`
    : "—";
}
function convert(value, factor) {
  return Number.isFinite(value) ? value * factor : null;
}
function timeLabel(value) {
  if (!value) return "Waiting for first update";
  return new Date(value).toLocaleTimeString([], {
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
  });
}
function positionTimeLabel(value) {
  return Number.isFinite(value)
    ? new Date(value * 1000).toLocaleString([], {
        dateStyle: "medium",
        timeStyle: "short",
      })
    : "Not reported";
}
function compassDirection(degrees) {
  if (!Number.isFinite(degrees)) return "—";
  return [
    "N",
    "NNE",
    "NE",
    "ENE",
    "E",
    "ESE",
    "SE",
    "SSE",
    "S",
    "SSW",
    "SW",
    "WSW",
    "W",
    "WNW",
    "NW",
    "NNW",
  ][Math.round(degrees / 22.5) % 16];
}
function distanceFromZoneKm(flight, zone) {
  const toRad = (d) => (d * Math.PI) / 180;
  const dLat = toRad(flight.latitude - zone.latitude);
  const dLon = toRad(flight.longitude - zone.longitude);
  const a =
    Math.sin(dLat / 2) ** 2 +
    Math.cos(toRad(zone.latitude)) *
      Math.cos(toRad(flight.latitude)) *
      Math.sin(dLon / 2) ** 2;
  return 6371 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
}

/** Returns a CSS color string based on barometric altitude in metres. */
function altitudeColor(altitudeM, onGround) {
  if (onGround === true) return "#a8d8a8"; // on ground — soft green
  const alt = altitudeM ?? 0;
  if (alt < 1000) return "#f4d35e"; // low  — yellow
  if (alt < 6000) return "#78adff"; // medium — blue
  if (alt < 10000) return "#54e2c1"; // cruise — teal
  return "#c084fc"; // high cruise — purple
}

function createPlaneIcon(heading = 0, selected = false, color = "#54e2c1") {
  const element = document.createElement("span");
  element.className = `plane-icon${selected ? " is-selected" : ""}`;
  element.style.setProperty("--heading", `${Number(heading) || 0}deg`);
  element.style.setProperty("--plane-color", color);
  element.innerHTML = "✈";
  return element;
}

function positionSourceName(source) {
  return (
    { 0: "ADS-B", 1: "ASTERIX", 2: "MLAT", 3: "FLARM" }[source] ??
    "Not reported"
  );
}

// ─── MapLibre map ──────────────────────────────────────────────────────────────

function geoJsonFeatureCollection(features) {
  return { type: "FeatureCollection", features };
}

function pointFeature(longitude, latitude, properties = {}) {
  return {
    type: "Feature",
    properties,
    geometry: { type: "Point", coordinates: [longitude, latitude] },
  };
}

function zonePolygon(center, radiusKm) {
  const coordinates = [];
  const latitudeScale = 111.32;
  const longitudeScale = latitudeScale * Math.cos((center[0] * Math.PI) / 180);
  for (let step = 0; step <= 96; step += 1) {
    const angle = (step / 96) * Math.PI * 2;
    coordinates.push([
      center[1] + (Math.cos(angle) * radiusKm) / Math.max(longitudeScale, 0.01),
      center[0] + (Math.sin(angle) * radiusKm) / latitudeScale,
    ]);
  }
  return geoJsonFeatureCollection([{
    type: "Feature",
    properties: {},
    geometry: { type: "Polygon", coordinates: [coordinates] },
  }]);
}

function addMapLayers(map, data) {
  map.addSource("watch-zone", { type: "geojson", data: zonePolygon(data.center, data.radiusKm) });
  map.addLayer({ id: "watch-zone-fill", type: "fill", source: "watch-zone", paint: { "fill-color": "#54e2c1", "fill-opacity": 0.055 } });
  map.addLayer({ id: "watch-zone-line", type: "line", source: "watch-zone", paint: { "line-color": "#54e2c1", "line-width": 1.5, "line-opacity": 0.75, "line-dasharray": [3, 3] } });
  map.addSource("aircraft-heat", { type: "geojson", data: geoJsonFeatureCollection([]) });
  map.addLayer({ id: "aircraft-heat", type: "heatmap", source: "aircraft-heat", maxzoom: 13, paint: {
    "heatmap-weight": 1,
    "heatmap-intensity": ["interpolate", ["linear"], ["zoom"], 5, 1.4, 12, 3.2],
    "heatmap-radius": ["interpolate", ["linear"], ["zoom"], 5, 24, 12, 38],
    "heatmap-opacity": 0.78,
    "heatmap-color": ["interpolate", ["linear"], ["heatmap-density"], 0, "rgba(43, 112, 255, 0)", 0.25, "#4d8fff", 0.48, "#38cdb8", 0.72, "#a9e66e", 1, "#ffbb68"],
  } });
  map.addSource("aircraft-trail", { type: "geojson", data: geoJsonFeatureCollection([]) });
  map.addLayer({ id: "aircraft-trail-glow", type: "line", source: "aircraft-trail", layout: { "line-cap": "round", "line-join": "round" }, paint: { "line-color": "#54e2c1", "line-width": 9, "line-opacity": 0.2 } });
  map.addLayer({ id: "aircraft-trail-line", type: "line", source: "aircraft-trail", layout: { "line-cap": "round", "line-join": "round" }, paint: { "line-color": "#68f0d0", "line-width": 3.5, "line-opacity": 0.95 } });
  map.addSource("aircraft-trail-points", { type: "geojson", data: geoJsonFeatureCollection([]) });
  map.addLayer({ id: "aircraft-trail-points", type: "circle", source: "aircraft-trail-points", paint: {
    "circle-radius": ["case", ["==", ["get", "kind"], "end"], 6, 4],
    "circle-color": "#54e2c1",
    "circle-stroke-color": "#fff",
    "circle-stroke-width": 2,
  } });
}

function MapView({ center, recenter, dark, flights, selected, showHeatmap, showTrails, trailPositions, watchPin, radiusKm, onPick, onSelect }) {
  const containerRef = useRef(null);
  const mapRef = useRef(null);
  const markersRef = useRef([]);
  const watchMarkerRef = useRef(null);
  const readyRef = useRef(false);
  const latestRef = useRef({ center, dark, flights, selected, showHeatmap, showTrails, trailPositions, watchPin, radiusKm, onPick, onSelect });
  const previousDarkRef = useRef(dark);
  latestRef.current = { center, dark, flights, selected, showHeatmap, showTrails, trailPositions, watchPin, radiusKm, onPick, onSelect };

  useEffect(() => {
    const map = new MapLibreMap({
      container: containerRef.current,
      style: OPENFREEMAP_STYLE[dark ? "dark" : "light"],
      center: [center[1], center[0]],
      zoom: 8,
      attributionControl: true,
    });
    mapRef.current = map;
    map.addControl(new NavigationControl({ visualizePitch: true }), "top-right");
    map.on("click", (event) => latestRef.current.onPick(event.lngLat.lat, event.lngLat.lng));
    map.once("load", () => {
      readyRef.current = true;
      addMapLayers(map, latestRef.current);
      renderMapData(map, latestRef.current, markersRef, watchMarkerRef);
    });
    return () => {
      readyRef.current = false;
      markersRef.current.forEach((marker) => marker.remove());
      markersRef.current = [];
      watchMarkerRef.current?.remove();
      watchMarkerRef.current = null;
      map.remove();
      mapRef.current = null;
    };
  }, []);

  useEffect(() => {
    const map = mapRef.current;
    if (!map || previousDarkRef.current === dark) return;
    previousDarkRef.current = dark;
    readyRef.current = false;
    map.setStyle(OPENFREEMAP_STYLE[dark ? "dark" : "light"]);
    map.once("style.load", () => {
      readyRef.current = true;
      addMapLayers(map, latestRef.current);
      renderMapData(map, latestRef.current, markersRef, watchMarkerRef);
    });
  }, [dark]);

  useEffect(() => {
    const map = mapRef.current;
    if (!map || !readyRef.current) return;
    map.flyTo({ center: [center[1], center[0]], zoom: 8, duration: 800 });
  }, [center[0], center[1], recenter]);

  useEffect(() => {
    const map = mapRef.current;
    if (map && readyRef.current) renderMapData(map, latestRef.current, markersRef, watchMarkerRef);
  }, [flights, selected, showHeatmap, showTrails, trailPositions, watchPin, center[0], center[1], radiusKm]);

  return <div ref={containerRef} className="flight-map" aria-label="Interactive aircraft map" />;
}

function renderMapData(map, data, markersRef, watchMarkerRef) {
  if (!map.getSource("watch-zone")) return;
  map.getSource("watch-zone").setData(zonePolygon(data.center, data.radiusKm));
  map.setLayoutProperty("aircraft-heat", "visibility", data.showHeatmap ? "visible" : "none");
  const heat = map.getSource("aircraft-heat");
  heat?.setData(geoJsonFeatureCollection(data.flights.filter((f) => Number.isFinite(f.latitude) && Number.isFinite(f.longitude)).map((f) => pointFeature(f.longitude, f.latitude))));
  const points = data.trailPositions ?? [];
  const trailFeatures = points.length > 1 ? [{ type: "Feature", properties: {}, geometry: { type: "LineString", coordinates: points.map((p) => [p.longitude, p.latitude]) } }] : [];
  map.getSource("aircraft-trail")?.setData(geoJsonFeatureCollection(trailFeatures));
  map.getSource("aircraft-trail-points")?.setData(geoJsonFeatureCollection(points.length > 1 ? [
    pointFeature(points[0].longitude, points[0].latitude, { kind: "start" }),
    pointFeature(points[points.length - 1].longitude, points[points.length - 1].latitude, { kind: "end" }),
  ] : []));
  map.setLayoutProperty("aircraft-trail-glow", "visibility", data.showTrails && points.length > 1 ? "visible" : "none");
  map.setLayoutProperty("aircraft-trail-line", "visibility", data.showTrails && points.length > 1 ? "visible" : "none");
  map.setLayoutProperty("aircraft-trail-points", "visibility", data.showTrails && points.length > 1 ? "visible" : "none");
  markersRef.current.forEach((marker) => marker.remove());
  markersRef.current = data.flights.filter((flight) => Number.isFinite(flight.latitude) && Number.isFinite(flight.longitude)).map((flight) => {
    const color = altitudeColor(flight.barometricAltitude, flight.onGround);
    const marker = new Marker({ element: createPlaneIcon(flight.heading, data.selected === flight.icao24, color), anchor: "center" })
      .setLngLat([flight.longitude, flight.latitude])
      .setPopup(new Popup({ offset: 16, closeButton: false }).setText(flight.callsign?.trim() || flight.icao24))
      .addTo(map);
    marker.getElement().addEventListener("click", () => data.onSelect(flight.icao24));
    return marker;
  });
  const pin = watchMarkerRef.current;
  if (!pin) {
    const element = document.createElement("span");
    element.className = "watch-pin";
    element.textContent = "●";
    element.setAttribute("aria-hidden", "true");
    watchMarkerRef.current = new Marker({ element, anchor: "center" })
      .setLngLat([data.watchPin.longitude, data.watchPin.latitude])
      .addTo(map);
  }
  watchMarkerRef.current.setLngLat([data.watchPin.longitude, data.watchPin.latitude]);
  watchMarkerRef.current.setPopup(new Popup({ offset: 16 }).setText(data.watchPin.label));
}

function makePlaceLabel(properties = {}) {
  return [
    properties.name,
    properties.housenumber && properties.street
      ? `${properties.housenumber} ${properties.street}`
      : properties.street,
    properties.city ?? properties.locality ?? properties.district,
    properties.state,
    properties.country,
  ]
    .filter(Boolean)
    .filter((part, index, parts) => parts.indexOf(part) === index)
    .join(", ");
}

// ─── ProfilesPanel ────────────────────────────────────────────────────────────

function ProfilesPanel({ zone, onApply, onClose }) {
  const { profiles, activeId, saveProfile, deleteProfile, setActive } =
    useProfiles();
  const [newName, setNewName] = useState("");
  const [saveError, setSaveError] = useState("");

  function handleSave(event) {
    event.preventDefault();
    if (!newName.trim()) {
      setSaveError("Enter a name.");
      return;
    }
    saveProfile(newName.trim(), zone);
    setNewName("");
    setSaveError("");
  }

  function handleApply(profile) {
    setActive(profile.id);
    onApply({
      latitude: profile.latitude,
      longitude: profile.longitude,
      radiusKm: profile.radiusKm,
    });
    onClose();
  }

  return (
    <div className="profiles-panel">
      <div className="profiles-heading">
        <strong>Saved zones</strong>
        <button
          className="close-detail"
          onClick={onClose}
          aria-label="Close profiles"
        >
          ×
        </button>
      </div>
      {profiles.length === 0 ? (
        <p className="profiles-empty">
          No saved zones yet. Save the current zone below.
        </p>
      ) : (
        <ul className="profiles-list">
          {profiles.map((p) => (
            <li key={p.id} className={p.id === activeId ? "active" : ""}>
              <button className="profile-apply" onClick={() => handleApply(p)}>
                <strong>{p.name}</strong>
                <span>
                  {number(p.latitude, 4)}, {number(p.longitude, 4)} ·{" "}
                  {number(p.radiusKm, 0)} km
                </span>
              </button>
              <button
                className="profile-delete"
                onClick={() => deleteProfile(p.id)}
                title="Delete"
              >
                ×
              </button>
            </li>
          ))}
        </ul>
      )}
      <form className="profiles-save" onSubmit={handleSave}>
        <input
          value={newName}
          onChange={(e) => {
            setNewName(e.target.value);
            setSaveError("");
          }}
          placeholder="Name for current zone…"
          maxLength={40}
        />
        <button type="submit">Save</button>
      </form>
      {saveError && <p className="zone-error">{saveError}</p>}
    </div>
  );
}

// ─── ShortcutsPanel ───────────────────────────────────────────────────────────

function ShortcutsPanel({ onClose }) {
  return (
    <div className="shortcuts-panel">
      <div className="profiles-heading">
        <strong>Keyboard shortcuts</strong>
        <button
          className="close-detail"
          onClick={onClose}
          aria-label="Close shortcuts"
        >
          ×
        </button>
      </div>
      <table className="shortcuts-table">
        <tbody>
          <tr>
            <td>
              <kbd>/</kbd>
            </td>
            <td>Focus search</td>
          </tr>
          <tr>
            <td>
              <kbd>Esc</kbd>
            </td>
            <td>Clear search / close panel</td>
          </tr>
          <tr>
            <td>
              <kbd>R</kbd>
            </td>
            <td>Fetch latest OpenSky snapshot</td>
          </tr>
          <tr>
            <td>
              <kbd>H</kbd>
            </td>
            <td>Toggle heatmap</td>
          </tr>
          <tr>
            <td>
              <kbd>T</kbd>
            </td>
            <td>Toggle aircraft trails</td>
          </tr>
          <tr>
            <td>
              <kbd>M</kbd>
            </td>
            <td>Toggle map style (dark / light)</td>
          </tr>
          <tr>
            <td>
              <kbd>?</kbd>
            </td>
            <td>Show / hide this panel</td>
          </tr>
          <tr>
            <td>
              <kbd>X</kbd>
            </td>
            <td>Export visible flights as CSV</td>
          </tr>
        </tbody>
      </table>
    </div>
  );
}

// ─── Main App ─────────────────────────────────────────────────────────────────

function App() {
  const [connection, setConnection] = useState("connecting");
  const [activeView, setActiveView] = useState("live");
  const [retry, setRetry] = useState(0);
  const [recenter, setRecenter] = useState(0);
  const [update, setUpdate] = useState(null);
  const [zone, setZone] = useState(DEFAULT_ZONE);
  const [zoneForm, setZoneForm] = useState({
    latitude: String(DEFAULT_ZONE.latitude),
    longitude: String(DEFAULT_ZONE.longitude),
    radiusKm: String(DEFAULT_ZONE.radiusKm),
  });
  const [zoneEditorOpen, setZoneEditorOpen] = useState(false);
  const [zoneSaving, setZoneSaving] = useState(false);
  const [zoneError, setZoneError] = useState("");
  const [watchPin, setWatchPin] = useState({
    latitude: DEFAULT_ZONE.latitude,
    longitude: DEFAULT_ZONE.longitude,
    label: "Default watch zone",
  });
  const [locationQuery, setLocationQuery] = useState("");
  const [locationResults, setLocationResults] = useState([]);
  const [locationStatus, setLocationStatus] = useState("");
  const [locationSearching, setLocationSearching] = useState(false);
  const [selected, setSelected] = useState(null);
  const [routeDetails, setRouteDetails] = useState(null);
  const [routeLoading, setRouteLoading] = useState(false);
  const [trailPositions, setTrailPositions] = useState([]);
  const [query, setQuery] = useState("");
  const [nearbyOnly, setNearbyOnly] = useState(true);
  const [publishState, setPublishState] = useState("idle");
  const [publishError, setPublishError] = useState("");
  const [zoneAlerts, setZoneAlerts] = useState([]);
  const [alertHistory, setAlertHistory] = useState([]);
  // UI toggles
  const [showHeatmap, setShowHeatmap] = useState(false);
  const [showTrails, setShowTrails] = useState(false);
  const [darkMap, setDarkMap] = useState(false);
  const [profilesOpen, setProfilesOpen] = useState(false);
  const [shortcutsOpen, setShortcutsOpen] = useState(false);
  const [ingestionRunning, setIngestionRunning] = useState(false);
  const [ingestionAvailable, setIngestionAvailable] = useState(false);
  const [reconnectSecondsLeft, setReconnectSecondsLeft] = useState(null);

  const retryCount = useRef(0);
  const socketRef = useRef(null);
  const retryTimer = useRef(null);
  const searchRef = useRef(null);
  const seenZoneAlertIds = useRef(new Set());
  const locationRequested = useRef(false);
  const lastAddressSearchAt = useRef(0);

  const {
    profiles,
    activeProfile,
    saveProfile,
    setActive: setActiveProfile,
  } = useProfiles();

  // Load the saved watch zone, then center on the browser's location when allowed.
  useEffect(() => {
    let active = true;
    const useCurrentLocation = (radiusKm) => {
      if (locationRequested.current) return;
      if (!navigator.geolocation) {
        if (active)
          setLocationStatus(
            "Search for a ZIP code or address to choose a location.",
          );
        return;
      }
      locationRequested.current = true;
      navigator.geolocation.getCurrentPosition(
        ({ coords }) => {
          if (active) {
            applyWatchLocation(
              coords.latitude,
              coords.longitude,
              "Your current location",
              radiusKm,
            );
          }
        },
        () => {
          if (active) setLocationStatus("Using your saved watch zone.");
        },
        { enableHighAccuracy: false, maximumAge: 300000, timeout: 10000 },
      );
    };

    fetch("/realtime/watch-zone")
      .then((r) => (r.ok ? r.json() : Promise.reject()))
      .then((z) => {
        if (active) {
          setZone(z);
          setWatchPin({
            latitude: z.latitude,
            longitude: z.longitude,
            label: "Saved watch zone",
          });
          setZoneForm({
            latitude: String(z.latitude),
            longitude: String(z.longitude),
            radiusKm: String(z.radiusKm),
          });
          useCurrentLocation(z.radiusKm);
        }
      })
      .catch(() => useCurrentLocation(DEFAULT_ZONE.radiusKm));
    fetch("/ingestion/status")
      .then((r) => (r.ok ? r.json() : Promise.reject()))
      .then((s) => {
        if (active) {
          setIngestionAvailable(s.available);
          setIngestionRunning(s.running);
        }
      })
      .catch(() => {});
    return () => {
      active = false;
      // React StrictMode replays effects in development. Let its second pass
      // request location too; the first pass's callback is intentionally ignored.
      locationRequested.current = false;
    };
  }, []);

  const flights = update?.flights ?? [];
  const nearbyFlights = update?.nearbyFlights ?? [];
  const visibleFlights = useMemo(
    () => (nearbyOnly ? nearbyFlights.map((item) => item.flight) : flights),
    [nearbyOnly, nearbyFlights, flights],
  );
  const filteredFlights = useMemo(() => {
    const search = query.trim().toLowerCase();
    if (!search) return visibleFlights;
    return visibleFlights.filter((f) =>
      [f.callsign, f.icao24, f.originCountry].some((v) =>
        v?.toLowerCase().includes(search),
      ),
    );
  }, [query, visibleFlights]);
  const center = useMemo(
    () => [
      zone.latitude ?? DEFAULT_ZONE.latitude,
      zone.longitude ?? DEFAULT_ZONE.longitude,
    ],
    [zone.latitude, zone.longitude],
  );
  // WebSocket
  const connect = useCallback(() => {
    if (retryTimer.current) clearTimeout(retryTimer.current);
    const prev = socketRef.current;
    socketRef.current = null;
    prev?.close();
    setConnection("connecting");
    const protocol = window.location.protocol === "https:" ? "wss:" : "ws:";
    const socket = new WebSocket(
      `${protocol}//${window.location.host}/ws/flights`,
    );
    socketRef.current = socket;
    socket.onopen = () => {
      if (socketRef.current !== socket) return;
      retryCount.current = 0;
      setReconnectSecondsLeft(null);
      setConnection("connected");
    };
    socket.onmessage = (event) => {
      if (socketRef.current !== socket) return;
      try {
        const msg = JSON.parse(event.data);
        if (msg.type === "flight-snapshot") {
          setUpdate(msg);
          setPublishError("");
        } else if (
          msg.type === "zone-entry" &&
          typeof msg.alertId === "string"
        ) {
          if (seenZoneAlertIds.current.has(msg.alertId)) return;
          seenZoneAlertIds.current.add(msg.alertId);
          if (seenZoneAlertIds.current.size > 500)
            seenZoneAlertIds.current.delete(
              seenZoneAlertIds.current.values().next().value,
            );
          setZoneAlerts((prev) =>
            [msg, ...prev.filter((a) => a.alertId !== msg.alertId)].slice(0, 3),
          );
          // Append to rolling history (keep last 50)
          setAlertHistory((prev) =>
            [
              {
                ...msg,
                occurredAt: msg.occurredAt ?? new Date().toISOString(),
              },
              ...prev,
            ].slice(0, 50),
          );
        }
      } catch {
        setPublishError(
          "Received an unreadable update from the flight stream.",
        );
      }
    };
    socket.onerror = () => {
      if (socketRef.current === socket) setConnection("error");
    };
    socket.onclose = () => {
      if (socketRef.current !== socket) return;
      socketRef.current = null;
      setConnection((c) => (c === "error" ? "error" : "disconnected"));
      retryCount.current += 1;
      const delay = Math.min(
        1000 * 2 ** (retryCount.current - 1),
        MAX_RETRY_MS,
      );
      setReconnectSecondsLeft(Math.round(delay / 1000));
      const countdownInterval = window.setInterval(() => {
        setReconnectSecondsLeft((s) => {
          if (s === null || s <= 1) {
            window.clearInterval(countdownInterval);
            return null;
          }
          return s - 1;
        });
      }, 1000);
      retryTimer.current = setTimeout(connect, delay);
    };
  }, []);

  useEffect(() => {
    // React StrictMode replays effects in development. Defer the first
    // connection so its immediate cleanup cancels before opening a socket.
    const connectTimer = window.setTimeout(connect, 0);
    return () => {
      window.clearTimeout(connectTimer);
      if (retryTimer.current) clearTimeout(retryTimer.current);
      const s = socketRef.current;
      socketRef.current = null;
      s?.close();
    };
  }, [connect, retry]);

  // Keyboard shortcuts
  useEffect(() => {
    function onKey(e) {
      const tag = e.target instanceof HTMLElement ? e.target.tagName : "";
      const inInput = ["INPUT", "TEXTAREA"].includes(tag);
      if (e.key === "/" && !inInput) {
        e.preventDefault();
        searchRef.current?.focus();
      } else if (e.key === "Escape") {
        if (e.target === searchRef.current) {
          setQuery("");
          searchRef.current?.blur();
        } else {
          setShortcutsOpen(false);
          setProfilesOpen(false);
        }
      } else if (!inInput) {
        if (e.key === "r" || e.key === "R") publishSnapshot();
        else if (e.key === "h" || e.key === "H") setShowHeatmap((v) => !v);
        else if (e.key === "t" || e.key === "T") setShowTrails((v) => !v);
        else if (e.key === "m" || e.key === "M") setDarkMap((v) => !v);
        else if (e.key === "x" || e.key === "X") exportCsv();
        else if (e.key === "?") setShortcutsOpen((v) => !v);
      }
    }
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  // Trail fetch when selected aircraft changes
  useEffect(() => {
    if (!selected || !showTrails) {
      setTrailPositions([]);
      return;
    }
    let active = true;
    fetch(`/flights/${encodeURIComponent(selected)}/history`)
      .then((r) => (r.ok ? r.json() : []))
      .then((pts) => {
        if (active) setTrailPositions(pts);
      })
      .catch(() => {
        if (active) setTrailPositions([]);
      });
    return () => {
      active = false;
    };
  }, [selected, showTrails, update?.snapshotsConsumed]);

  function exportCsv() {
    if (!filteredFlights.length) return;
    const headers = [
      "icao24",
      "callsign",
      "originCountry",
      "latitude",
      "longitude",
      "barometricAltitude",
      "velocity",
      "heading",
      "verticalRate",
      "onGround",
      "squawk",
    ];
    const rows = filteredFlights.map((f) =>
      headers
        .map((h) => {
          const v = f[h];
          if (v === null || v === undefined) return "";
          const s = String(v);
          return s.includes(",") || s.includes('"')
            ? `"${s.replace(/"/g, '""')}"`
            : s;
        })
        .join(","),
    );
    const csv = [headers.join(","), ...rows].join("\n");
    const blob = new Blob([csv], { type: "text/csv" });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = `skylens-flights-${new Date().toISOString().slice(0, 19).replace(/:/g, "-")}.csv`;
    a.click();
    URL.revokeObjectURL(url);
  }

  async function publishSnapshot() {
    setPublishState("publishing");
    setPublishError("");
    try {
      const r = await fetch("/flights/publish", { method: "POST" });
      if (!r.ok) {
        const d = await r.text();
        throw new Error(d || `Request failed (${r.status})`);
      }
      setPublishState("sent");
      window.setTimeout(() => setPublishState("idle"), 2500);
    } catch (err) {
      setPublishState("idle");
      setPublishError(
        err instanceof Error
          ? err.message
          : "Could not request a flight snapshot.",
      );
    }
  }

  function applyWatchLocation(
    latitude,
    longitude,
    label,
    radiusKm = zone.radiusKm,
  ) {
    const next = { latitude, longitude, radiusKm };
    setZone(next);
    setZoneForm((form) => ({ ...form, radiusKm: String(radiusKm) }));
    setWatchPin({ latitude, longitude, label });
    setRecenter((value) => value + 1);
    setSelected(null);
    setLocationResults([]);
    setLocationStatus(`${label} · watch zone moved`);
    setZoneError("");

    fetch("/realtime/watch-zone", {
      method: "PUT",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(next),
    })
      .then((response) => {
        if (!response.ok) throw new Error(`Save failed (${response.status})`);
        return response.json();
      })
      .then((saved) => setZone(saved))
      .catch(() => {
        setLocationStatus(`${label} · map moved; backend zone was not saved`);
      });
  }

  async function searchLocation(event) {
    event.preventDefault();
    const search = locationQuery.trim();
    if (!search || locationSearching) return;
    const elapsed = Date.now() - lastAddressSearchAt.current;
    if (elapsed < 1100) {
      setLocationStatus("Please wait a moment before searching again.");
      return;
    }
    lastAddressSearchAt.current = Date.now();
    setLocationSearching(true);
    setLocationResults([]);
    setLocationStatus("Searching for that place…");
    try {
      if (/^\d{5}(?:-\d{4})?$/.test(search)) {
        const zip = search.slice(0, 5);
        const response = await fetch(
          `${POSTAL_LOOKUP_URL}${encodeURIComponent(zip)}`,
        );
        if (!response.ok) throw new Error("That ZIP code was not found.");
        const data = await response.json();
        const results = (data.places ?? []).map((place) => ({
          latitude: Number(place.latitude),
          longitude: Number(place.longitude),
          label: [place["place name"], place.state, data["post code"]]
            .filter(Boolean)
            .join(", "),
        }));
        if (!results.length) throw new Error("That ZIP code was not found.");
        if (results.length === 1) {
          const place = results[0];
          applyWatchLocation(place.latitude, place.longitude, place.label);
        } else {
          setLocationResults(results);
          setLocationStatus("Choose a place for that ZIP code.");
        }
      } else {
        const params = new URLSearchParams({
          q: search,
          limit: "5",
          lat: String(zone.latitude),
          lon: String(zone.longitude),
        });
        const response = await fetch(`${ADDRESS_SEARCH_URL}?${params}`);
        if (!response.ok) throw new Error("Address search is unavailable.");
        const data = await response.json();
        const results = (data.features ?? [])
          .map((feature) => ({
            latitude: Number(feature.geometry?.coordinates?.[1]),
            longitude: Number(feature.geometry?.coordinates?.[0]),
            label: makePlaceLabel(feature.properties),
          }))
          .filter(
            (place) =>
              Number.isFinite(place.latitude) &&
              Number.isFinite(place.longitude),
          );
        if (!results.length) throw new Error("No matching places found.");
        setLocationResults(results);
        setLocationStatus("Choose the matching place.");
      }
    } catch (error) {
      setLocationStatus(
        error instanceof Error ? error.message : "Place search failed.",
      );
    } finally {
      setLocationSearching(false);
    }
  }

  function useCurrentLocation() {
    if (!navigator.geolocation) {
      setLocationStatus("Location access is not available in this browser.");
      return;
    }
    setLocationStatus("Finding your location…");
    navigator.geolocation.getCurrentPosition(
      ({ coords }) =>
        applyWatchLocation(
          coords.latitude,
          coords.longitude,
          "Your current location",
        ),
      () =>
        setLocationStatus(
          "Could not access your location. Check browser permission.",
        ),
      { enableHighAccuracy: false, maximumAge: 300000, timeout: 10000 },
    );
  }

  async function saveWatchZone(event) {
    event.preventDefault();
    setZoneSaving(true);
    setZoneError("");
    try {
      const payload = {
        latitude: zone.latitude,
        longitude: zone.longitude,
        radiusKm: Number(zoneForm.radiusKm),
      };
      const r = await fetch("/realtime/watch-zone", {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload),
      });
      if (!r.ok) {
        const ct = r.headers.get("content-type") ?? "";
        const body = ct.includes("json") ? await r.json() : await r.text();
        throw new Error(
          typeof body === "string"
            ? body
            : (body.detail ??
                body.message ??
                `Could not save watch zone (${r.status})`),
        );
      }
      const saved = await r.json();
      setZone(saved);
      setWatchPin((pin) => ({
        ...pin,
        latitude: saved.latitude,
        longitude: saved.longitude,
      }));
      setZoneEditorOpen(false);
    } catch (err) {
      setZoneError(
        err instanceof Error ? err.message : "Could not save this watch zone.",
      );
    } finally {
      setZoneSaving(false);
    }
  }

  function openZoneEditor() {
    setZoneForm({
      latitude: String(zone.latitude),
      longitude: String(zone.longitude),
      radiusKm: String(zone.radiusKm),
    });
    setZoneError("");
    setZoneEditorOpen((v) => !v);
  }

  async function toggleIngestion() {
    const endpoint = ingestionRunning ? "/ingestion/stop" : "/ingestion/start";
    try {
      const r = await fetch(endpoint, { method: "POST" });
      if (r.ok) {
        const data = await r.json();
        setIngestionRunning(data.running);
      }
    } catch {
      /* silent */
    }
  }

  function applyProfile(profileZone) {
    applyWatchLocation(
      profileZone.latitude,
      profileZone.longitude,
      profileZone.name,
      profileZone.radiusKm,
    );
  }

  const selectedFlight =
    filteredFlights.find((f) => f.icao24 === selected) ??
    flights.find((f) => f.icao24 === selected);
  const selectedCallsign = selectedFlight?.callsign?.trim() ?? "";

  // Route lookup
  useEffect(() => {
    if (!selected || !selectedFlight) {
      setRouteDetails(null);
      setRouteLoading(false);
      return;
    }
    if (!selectedCallsign) {
      setRouteDetails({ status: "invalid_callsign" });
      setRouteLoading(false);
      return;
    }
    let active = true;
    let pollTimer;
    setRouteDetails(null);
    setRouteLoading(true);
    const loadRoute = async () => {
      try {
        const response = await fetch(
          `/flights/${encodeURIComponent(selectedFlight.icao24)}/route?callsign=${encodeURIComponent(selectedCallsign)}`,
        );
        if (!response.ok) throw new Error("Route lookup failed");
        const details = await response.json();
        if (!active) return;
        setRouteDetails(details);
        if (details.status === "pending") {
          pollTimer = window.setTimeout(loadRoute, 5_000);
        } else {
          setRouteLoading(false);
        }
      } catch {
        if (active) {
          setRouteDetails({ status: "provider_error" });
          setRouteLoading(false);
        }
      }
    };
    loadRoute();
    return () => {
      active = false;
      window.clearTimeout(pollTimer);
    };
  }, [selected, selectedCallsign, Boolean(selectedFlight)]);

  const connected = connection === "connected";
  return (
    <main className="app-shell">
      <header className="topbar">
        <a className="brand" href="#" aria-label="SkyLens home">
          <span className="brand-mark">
            <span />
          </span>
          <span className="brand-name">
            SKY<span>LENS</span>
          </span>
        </a>
        <div className="topbar-controls">
          {ingestionAvailable && (
            <button
              className={`ingestion-toggle ${ingestionRunning ? "running" : ""}`}
              onClick={toggleIngestion}
              title={
                ingestionRunning
                  ? "Pause automatic OpenSky snapshots"
                  : "Start automatic OpenSky snapshots"
              }
            >
              {ingestionRunning ? "Auto on" : "Auto off"}
            </button>
          )}
          <button
            className="topbar-icon-btn"
            onClick={() => {
              setProfilesOpen((v) => !v);
              setShortcutsOpen(false);
            }}
            title="Saved zones"
          >
            ⊡
          </button>
          <button
            className="topbar-icon-btn"
            onClick={() => {
              setShortcutsOpen((v) => !v);
              setProfilesOpen(false);
            }}
            title="Keyboard shortcuts"
          >
            ?
          </button>
        </div>
        <div
          className={`connection-state ${connected ? "online" : ""}`}
          aria-live="polite"
        >
          <span className="connection-pulse" />
          <span>
            {
              {
                connected: "Live",
                connecting: "Connecting",
                disconnected: reconnectSecondsLeft
                  ? `Retry in ${reconnectSecondsLeft}s`
                  : "Reconnecting",
                error: "Disconnected",
              }[connection]
            }
          </span>
          <button
            className="icon-button reconnect-button"
            title="Reconnect"
            onClick={() => setRetry((v) => v + 1)}
          >
            ↻
          </button>
        </div>
      </header>

      <nav className="app-nav" aria-label="Main navigation">
        <button
          className={activeView === "live" ? "active" : ""}
          onClick={() => setActiveView("live")}
          aria-current={activeView === "live" ? "page" : undefined}
        >
          <span>◎</span> Live airspace
        </button>
        <button
          className={activeView === "history" ? "active" : ""}
          onClick={() => setActiveView("history")}
          aria-current={activeView === "history" ? "page" : undefined}
        >
          <span>▤</span> Traffic &amp; history
        </button>
      </nav>

      {profilesOpen && (
        <div className="topbar-dropdown">
          <ProfilesPanel
            zone={zone}
            onApply={applyProfile}
            onClose={() => setProfilesOpen(false)}
          />
        </div>
      )}
      {shortcutsOpen && (
        <div className="topbar-dropdown">
          <ShortcutsPanel onClose={() => setShortcutsOpen(false)} />
        </div>
      )}

      {activeView === "live" ? (
      <section className="workspace">
        <div className="map-column">
          <div className="map-heading">
            <div>
              <p className="eyebrow">YOUR LIVE AIRSPACE VIEW</p>
              <h1>Explore nearby aircraft</h1>
              <p className="map-subtitle">
                See aircraft positions from the latest OpenSky snapshot.
              </p>
            </div>
            <div className="map-toolbar">
              <button
                className={`toolbar-toggle ${showHeatmap ? "active" : ""}`}
                onClick={() => setShowHeatmap((v) => !v)}
                title="Show where aircraft cluster in this snapshot (H)"
              >
                Density
              </button>
              <button
                className={`toolbar-toggle ${showTrails ? "active" : ""}`}
                onClick={() => setShowTrails((v) => !v)}
                title={
                  selected
                    ? "Show recent snapshot positions for the selected aircraft (T)"
                    : "Select an aircraft first to show its recent path"
                }
                disabled={!selected}
              >
                Selected trail
              </button>
              <div className="map-style-control" aria-label="Map style">
                <button
                  className={!darkMap ? "active" : ""}
                  onClick={() => setDarkMap(false)}
                  title="Use the light map"
                >
                  Light
                </button>
                <button
                  className={darkMap ? "active" : ""}
                  onClick={() => setDarkMap(true)}
                  title="Use the dark map"
                >
                  Dark
                </button>
              </div>
            </div>
          </div>

          <div className="quick-guide" aria-label="How to use SkyLens">
            <div className="quick-guide-title">
              <span className="guide-spark">✦</span>
              <div>
                <strong>New to SkyLens?</strong>
                <span>Three quick steps to explore</span>
              </div>
            </div>
            <div className="guide-step">
              <span>1</span>
              <div>
                <strong>Choose an area</strong>
                <small>Search, use your location, or click the map.</small>
              </div>
            </div>
            <div className="guide-step">
              <span>2</span>
              <div>
                <strong>Select an aircraft</strong>
                <small>Click a plane or choose it from the list.</small>
              </div>
            </div>
            <div className="guide-step">
              <span>3</span>
              <div>
                <strong>Refresh when needed</strong>
                <small>Moving the map doesn’t fetch new flights.</small>
              </div>
            </div>
          </div>

          <div className="location-tools">
            <div className="location-tools-heading">
              <div>
                <span className="section-number">01</span>
                <strong>Choose your watch area</strong>
              </div>
              <span className="watch-place-label" title={watchPin.label}>
                <i /> {watchPin.label}
              </span>
            </div>
            <form className="location-search" onSubmit={searchLocation}>
              <span aria-hidden="true">⌕</span>
              <input
                aria-label="Search by US ZIP code or address"
                value={locationQuery}
                onChange={(event) => setLocationQuery(event.target.value)}
                placeholder="Enter a ZIP code or address"
              />
              <button
                type="submit"
                disabled={locationSearching || !locationQuery.trim()}
              >
                {locationSearching ? "Searching…" : "Find place"}
              </button>
              <button
                className="locate-button"
                type="button"
                onClick={useCurrentLocation}
              >
                ◎ My location
              </button>
            </form>
            {locationStatus && (
              <p className="location-status" role="status">
                {locationStatus}
              </p>
            )}
            {locationResults.length > 0 && (
              <div
                className="location-results"
                aria-label="Place search results"
              >
                {locationResults.map((place, index) => (
                  <button
                    type="button"
                    key={`${place.latitude}-${place.longitude}-${index}`}
                    onClick={() =>
                      applyWatchLocation(
                        place.latitude,
                        place.longitude,
                        place.label,
                      )
                    }
                  >
                    <span>⌖</span>
                    {place.label || "Selected place"}
                  </button>
                ))}
              </div>
            )}
            <span className="location-hint">
              Click the map to move the pin. Dragging only changes the view.
            </span>
            <span className="location-attribution">
              Address search by{" "}
              <a
                href="https://github.com/komoot/photon"
                target="_blank"
                rel="noreferrer"
              >
                Photon
              </a>{" "}
              · ZIP lookup by{" "}
              <a
                href="https://www.zippopotam.us/"
                target="_blank"
                rel="noreferrer"
              >
                Zippopotam.us
              </a>
            </span>
          </div>

          <div className="map-summary">
            <strong>
              {nearbyFlights.length} aircraft in your area
            </strong>
            <span>
              {update?.normalizedFlightCount ?? 0} positioned in this snapshot
            </span>
            <span className="map-summary-time">
              Updated {timeLabel(update?.receivedAt)}
            </span>
          </div>

          <div className="map-frame">
            {!connected && (
              <div className="map-notice" role="status">
                <span className="notice-symbol">⌁</span>
                <div>
                  <strong>
                    {connection === "connecting"
                      ? "Connecting to flight stream"
                      : "Flight stream disconnected"}
                  </strong>
                  <span>
                    {connection === "connecting"
                      ? "The map will update as soon as the backend is available."
                      : "Trying to reconnect automatically."}
                  </span>
                </div>
              </div>
            )}
            <MapView
              center={center}
              recenter={recenter}
              dark={darkMap}
              flights={filteredFlights}
              selected={selected}
              showHeatmap={showHeatmap}
              showTrails={showTrails && Boolean(selected)}
              trailPositions={trailPositions}
              watchPin={watchPin}
              radiusKm={zone.radiusKm ?? DEFAULT_ZONE.radiusKm}
              onPick={(latitude, longitude) =>
                applyWatchLocation(
                  latitude,
                  longitude,
                  `Map pin ${latitude.toFixed(3)}, ${longitude.toFixed(3)}`,
                )
              }
              onSelect={setSelected}
            />
            {showHeatmap && (
              <div className="map-layer-note">
                <strong>Traffic density</strong>
                <span>
                  {filteredFlights.length
                    ? "Brighter areas mean more aircraft close together in this snapshot."
                    : "No aircraft in this view to form a density pattern."}
                </span>
              </div>
            )}
            {showTrails && selected && (
              <div className="map-layer-note trail-layer-note">
                <strong>Recent path</strong>
                <span>
                  {trailPositions.length > 1
                    ? `${trailPositions.length} recorded positions for the selected aircraft.`
                    : "Needs two snapshots. Auto updates build a path; manual refresh adds occasional points."}
                </span>
              </div>
            )}
            <div className="map-legend">
              <span>
                <i className="legend-plane">✈</i> AIRCRAFT
              </span>
              <span>
                <i className="legend-zone" /> WATCH ZONE
              </span>
              <span className="alt-legend">
                <span title="On the ground" style={{ color: "#a8d8a8" }}>■ GND</span>
                <span title="Below 3 km" style={{ color: "#f4d35e" }}>■ LOW</span>
                <span title="3–8 km altitude" style={{ color: "#78adff" }}>■ MID</span>
                <span title="Above 8 km" style={{ color: "#54e2c1" }}>■ HIGH</span>
                <span title="Above 11 km" style={{ color: "#c084fc" }}>■ CRUISE</span>
              </span>
            </div>
            <button
              className="map-recenter"
              onClick={() => setRecenter((v) => v + 1)}
              title="Center on watch zone"
            >
              ◎ <span>Watch zone</span>
            </button>
            <div className="map-attribution-note">POSITIONS FROM OPENSKY</div>
          </div>

        </div>

        <div className="side-column">
          <aside className="flight-panel">
            <div className="panel-topline">
              <div>
                <p className="eyebrow">FLIGHT LIST</p>
                <h2>
                  {nearbyOnly ? "Inside your area" : "All aircraft on map"}{" "}
                  <span className="count-badge">{filteredFlights.length}</span>
                </h2>
                <p className="panel-description">
                  {nearbyOnly
                    ? `Within ${number(zone.radiusKm, 0)} km of your watch pin.`
                    : "Every aircraft in the latest snapshot."}
                  {" "}Select one to see its position and details.
                </p>
              </div>
              <div className="panel-actions">
                <button className="zone-edit-button" onClick={openZoneEditor}>
                  {zoneEditorOpen ? "Close zone" : "Edit zone"}
                </button>
                <button
                  className="zone-edit-button export-btn"
                  title="Export visible flights as CSV"
                  onClick={exportCsv}
                  disabled={!filteredFlights.length}
                >
                  ↓ CSV
                </button>
                <button
                  className="refresh-button refresh-label-button"
                  title="Fetch the latest global flight snapshot from OpenSky"
                  disabled={publishState === "publishing"}
                  onClick={publishSnapshot}
                >
                  {publishState === "publishing"
                    ? "Fetching…"
                    : "↻ Refresh flights"}
                </button>
              </div>
            </div>

            {zoneEditorOpen && (
              <form className="zone-editor" onSubmit={saveWatchZone}>
                <div className="zone-editor-heading">
                  <strong>Watch zone settings</strong>
                  <span>Choose a place with search or a map pin</span>
                </div>
                <div className="zone-fields">
                  <label className="radius-field">
                    RADIUS · KM
                    <input
                      type="number"
                      required
                      min="0.1"
                      max="1000"
                      step="any"
                      value={zoneForm.radiusKm}
                      onChange={(e) =>
                        setZoneForm((f) => ({ ...f, radiusKm: e.target.value }))
                      }
                    />
                  </label>
                </div>
                {zoneError && (
                  <p className="zone-error" role="alert">
                    {zoneError}
                  </p>
                )}
                <button
                  className="save-zone-button"
                  type="submit"
                  disabled={zoneSaving}
                >
                  {zoneSaving ? "Saving…" : "Save watch zone"}
                </button>
                {profiles.length > 0 && (
                  <div className="zone-presets">
                    <span>SAVED ZONES</span>
                    {profiles.map((p) => (
                      <button
                        key={p.id}
                        type="button"
                        className="preset-chip"
                        onClick={() => applyProfile(p)}
                      >
                        {p.name}
                      </button>
                    ))}
                  </div>
                )}
              </form>
            )}

            <label className="search-box">
              <span>⌕</span>
              <input
                ref={searchRef}
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder="Search callsign, ICAO24, or country"
              />
              <kbd>/</kbd>
            </label>
            <div className="filter-row">
              <button
                className={nearbyOnly ? "filter-chip active" : "filter-chip"}
                onClick={() => setNearbyOnly(true)}
              >
                In watch zone
              </button>
              <button
                className={!nearbyOnly ? "filter-chip active" : "filter-chip"}
                onClick={() => setNearbyOnly(false)}
              >
                All on map
              </button>
              <span className="filter-explainer">
                {nearbyOnly ? "Filtered by distance" : "No distance filter"}
              </span>
            </div>

            <div className="flight-list" aria-live="polite">
              {filteredFlights.length === 0 ? (
                <div className="empty-state">
                  <span>⌁</span>
                  <strong>
                    {update
                      ? nearbyOnly
                        ? "No aircraft in this area"
                        : "No aircraft in this snapshot"
                      : connected
                        ? "Ready to find aircraft"
                        : "Waiting for the live connection"}
                  </strong>
                  <p>
                    {update
                      ? nearbyOnly
                        ? "Try a larger watch radius, move the pin, or view all aircraft on the map."
                        : "Refresh the snapshot to check for newer aircraft positions."
                      : "Choose a location, then fetch the latest aircraft positions from OpenSky."}
                  </p>
                  {!update && (
                    <button
                      className="empty-action"
                      onClick={publishSnapshot}
                      disabled={publishState === "publishing"}
                    >
                      {publishState === "publishing"
                        ? "Fetching…"
                        : "Fetch latest flights"}
                    </button>
                  )}
                </div>
              ) : (
                filteredFlights.map((flight) => {
                  const nearby = nearbyFlights.find(
                    (item) => item.flight.icao24 === flight.icao24,
                  );
                  const color = altitudeColor(
                    flight.barometricAltitude,
                    flight.onGround,
                  );
                  return (
                    <button
                      key={flight.icao24}
                      className={`flight-card ${selected === flight.icao24 ? "selected" : ""}`}
                      onClick={() => setSelected(flight.icao24)}
                    >
                      <span
                        className="flight-card-icon"
                        style={{
                          "--heading": `${Number(flight.heading) || 0}deg`,
                          "--plane-color": color,
                        }}
                      >
                        ✈
                      </span>
                      <span className="flight-main">
                        <strong>
                          {flight.callsign?.trim() || flight.icao24}
                        </strong>
                        <span>{flight.originCountry || "Unknown origin"}</span>
                      </span>
                      <span className="flight-distance">
                        {nearby
                          ? `${number(nearby.distanceKm, 1)} km`
                          : `${number(flight.barometricAltitude / 1000, 1)} km`}
                      </span>
                      <span className="flight-card-meta">
                        {nearby ? "FROM ZONE" : "ALT"}
                      </span>
                    </button>
                  );
                })
              )}
            </div>

            {selectedFlight && (
              <div className="detail-card">
                <div className="detail-heading">
                  <div>
                    <p className="eyebrow">AIRCRAFT DETAIL</p>
                    <strong>
                      {selectedFlight.callsign?.trim() || selectedFlight.icao24}
                    </strong>
                  </div>
                  <button
                    className="close-detail"
                    onClick={() => setSelected(null)}
                    aria-label="Close"
                  >
                    ×
                  </button>
                </div>
                <div className="route-unavailable">
                  <span>FLIGHT ROUTE</span>
                  {routeLoading ? (
                    <>
                      <strong>
                        Waiting for route batch: {selectedCallsign || "flight"}…
                      </strong>
                      <p>
                        ADSB.im batches requests for 30 seconds before sending
                        them.
                      </p>
                    </>
                  ) : ["matched", "uncertain"].includes(
                      routeDetails?.status,
                    ) ? (
                    <>
                      <strong>
                        {routeDetails.originCode || "Origin unknown"} →{" "}
                        {routeDetails.destinationCode || "Destination unknown"}
                      </strong>
                      <p>
                        {[
                          routeDetails.originCity || routeDetails.originName,
                          routeDetails.destinationCity ||
                            routeDetails.destinationName,
                        ]
                          .filter(Boolean)
                          .join(" → ") || "Airport names unavailable"}
                        {routeDetails.airline
                          ? ` · ${routeDetails.airline}`
                          : ""}
                      </p>
                      <small>
                        {routeDetails.status === "uncertain"
                          ? "Unverified route estimate. "
                          : ""}
                        Route data:{" "}
                        <a
                          href="https://adsb.im/"
                          target="_blank"
                          rel="noreferrer"
                        >
                          {routeDetails.provider}
                        </a>
                        . Routes are callsign estimates, not live flight plans.
                      </small>
                    </>
                  ) : (
                    <>
                      <strong>
                        {routeDetails?.status === "not_found"
                          ? "No route found"
                          : routeDetails?.status === "provider_error"
                            ? "Route lookup unavailable"
                            : routeDetails?.status === "not_in_latest_snapshot"
                              ? "No longer in latest snapshot"
                              : routeDetails?.status === "invalid_callsign"
                                ? "No usable callsign"
                                : "No route match"}
                      </strong>
                      <p>SkyLens checks ADSB.im's route data by callsign.</p>
                    </>
                  )}
                </div>
                <p className="detail-intro">
                  Position and altitude come from the latest aircraft report.
                  ICAO24 is the aircraft’s unique transponder address.
                </p>
                <div className="detail-grid">
                  <Detail
                    label="ICAO24"
                    value={selectedFlight.icao24 || "Unknown"}
                  />
                  <Detail
                    label="COUNTRY"
                    value={selectedFlight.originCountry || "Unknown"}
                  />
                  <Detail
                    label="POSITION"
                    value={`${number(selectedFlight.latitude, 4)}, ${number(selectedFlight.longitude, 4)}`}
                  />
                  <Detail
                    label="FROM ZONE"
                    value={`${number(distanceFromZoneKm(selectedFlight, zone), 1)} km`}
                  />
                  <Detail
                    label="BARO ALT"
                    value={`${number(selectedFlight.barometricAltitude, 0, " m")} / ${number(convert(selectedFlight.barometricAltitude, 3.28084), 0, " ft")}`}
                  />
                  <Detail
                    label="GEO ALT"
                    value={`${number(selectedFlight.geometricAltitude, 0, " m")} / ${number(convert(selectedFlight.geometricAltitude, 3.28084), 0, " ft")}`}
                  />
                  <Detail
                    label="SPEED"
                    value={`${number(convert(selectedFlight.velocity, 3.6), 0, " km/h")} / ${number(selectedFlight.velocity, 1, " m/s")}`}
                  />
                  <Detail
                    label="TRACK"
                    value={`${number(selectedFlight.heading, 0, "°")} ${compassDirection(selectedFlight.heading)}`}
                  />
                  <Detail
                    label="VERT RATE"
                    value={number(selectedFlight.verticalRate, 1, " m/s")}
                  />
                  <Detail
                    label="ON GROUND"
                    value={
                      selectedFlight.onGround == null
                        ? "Unknown"
                        : selectedFlight.onGround
                          ? "Yes"
                          : "No"
                    }
                  />
                  <Detail
                    label="SQUAWK"
                    value={selectedFlight.squawk || "Not reported"}
                  />
                  <Detail
                    label="POS SOURCE"
                    value={positionSourceName(selectedFlight.positionSource)}
                  />
                  <Detail
                    label="LAST POS"
                    value={positionTimeLabel(selectedFlight.positionUpdatedAt)}
                  />
                  <Detail
                    label="LAST CONTACT"
                    value={positionTimeLabel(selectedFlight.observedAt)}
                  />
                </div>
                {showTrails && trailPositions.length > 1 && (
                  <p className="trail-note">
                    ↳ {trailPositions.length} trail positions on map
                  </p>
                )}
              </div>
            )}

            <div className="panel-footer">
              <span className={`footer-dot ${connected ? "active" : ""}`} />
              {connected ? "Receiving live updates" : "Waiting for backend"}
              <span className="footer-time">
                {timeLabel(update?.receivedAt)}
              </span>
            </div>
          </aside>
        </div>
      </section>
      ) : (
        <section className="history-workspace">
          <div className="history-page-heading">
            <div>
              <p className="eyebrow">UNDERSTAND THE TRAFFIC</p>
              <h1>Traffic &amp; history</h1>
              <p>
                Explore this snapshot, saved hourly trends, and watch-zone entries.
              </p>
            </div>
            <button className="back-live-button" onClick={() => setActiveView("live")}>
              ← Back to live map
            </button>
          </div>
          <div className="history-info-banner">
            <span>i</span>
            <p>
              Live statistics describe the current snapshot. Hourly traffic history
              needs automatic ingestion and AWS Insights storage. Entry alerts are
              kept for this browser session only.
            </p>
          </div>
          <div className="history-grid">
            <StatsPanel flights={flights} />
            <InsightsPanel />
            <AlertHistoryPanel
              alerts={alertHistory}
              onClear={() => setAlertHistory([])}
            />
          </div>
        </section>
      )}

      {zoneAlerts.length > 0 && (
        <div
          className="zone-alert-stack"
          aria-live="polite"
          aria-label="Watch zone alerts"
        >
          {zoneAlerts.map((alert) => (
            <div className="zone-entry-alert" key={alert.alertId} role="status">
              <span className="zone-alert-icon">↗</span>
              <div className="zone-alert-copy">
                <strong>AIRCRAFT ENTERED WATCH ZONE</strong>
                <span>
                  {alert.callsign?.trim() || alert.icao24 || "Unknown"} ·{" "}
                  {alert.icao24 || "No ICAO24"}
                </span>
                <small>{number(alert.distanceKm, 1)} km from zone center</small>
              </div>
              <button
                onClick={() =>
                  setZoneAlerts((a) =>
                    a.filter((x) => x.alertId !== alert.alertId),
                  )
                }
                aria-label="Dismiss"
              >
                ×
              </button>
            </div>
          ))}
        </div>
      )}
      {publishError && (
        <div className="toast-error" role="alert">
          <span>!</span>
          {publishError}
          <button onClick={() => setPublishError("")} aria-label="Dismiss">
            ×
          </button>
        </div>
      )}
      {publishState === "sent" && (
        <div className="toast-success" role="status">
          Snapshot request sent
        </div>
      )}
    </main>
  );
}

// ─── InsightsPanel ────────────────────────────────────────────────────────────

function InsightsPanel() {
  const [state, setState] = useState({
    status: "loading",
    summary: null,
    busyTimes: [],
    anomalies: [],
    error: "",
  });
  const [token, setToken] = useState(0);

  useEffect(() => {
    let active = true;
    setState((c) => ({
      ...c,
      status: c.summary ? "refreshing" : "loading",
      error: "",
    }));
    Promise.all([
      fetch("/insights/summary"),
      fetch("/insights/busy-times?limit=8"),
      fetch("/insights/anomalies?limit=8"),
    ])
      .then(async ([sRes, bRes, aRes]) => {
        const bad = [sRes, bRes, aRes].find((r) => !r.ok);
        if (bad)
          throw new Error(
            bad.status === 404
              ? "Enable Insights and configure the results table to view traffic summaries."
              : `Insights request failed (${bad.status}).`,
          );
        const [summary, busyTimes, anomalies] = await Promise.all([
          sRes.json(),
          bRes.json(),
          aRes.json(),
        ]);
        if (active)
          setState({
            status: "ready",
            summary,
            busyTimes,
            anomalies,
            error: "",
          });
      })
      .catch((err) => {
        if (active)
          setState((c) => ({
            ...c,
            status: "error",
            error: err instanceof Error ? err.message : "Insights unavailable.",
          }));
      });
    return () => {
      active = false;
    };
  }, [token]);

  const { summary } = state;
  return (
    <section className="insights-panel" aria-labelledby="insights-title">
      <div className="insights-heading">
        <div>
          <p className="eyebrow">TRAFFIC HISTORY</p>
          <h2 id="insights-title">Insights</h2>
        </div>
        <button
          className="refresh-button"
          type="button"
          title="Refresh insights"
          onClick={() => setToken((v) => v + 1)}
          disabled={state.status === "loading" || state.status === "refreshing"}
        >
          ↻
        </button>
      </div>
      {state.error ? (
        <p className="insights-message" role="status">
          {state.error}
        </p>
      ) : !summary?.available ? (
        <p className="insights-message">
          {state.status === "loading" || state.status === "refreshing"
            ? "Loading saved summaries…"
            : "No saved hourly traffic yet. Enable automatic ingestion and AWS Insights storage to build history."}
        </p>
      ) : (
        <>
          <div className="insights-metrics">
            <div>
              <span>AVG OBSERVED</span>
              <strong>
                {Math.round(summary.averageObservedFlights).toLocaleString()}
              </strong>
            </div>
            <div>
              <span>PEAK OBSERVED</span>
              <strong>{summary.peakObservedFlights.toLocaleString()}</strong>
            </div>
            <div>
              <span>SNAPSHOTS</span>
              <strong>{summary.snapshotCount.toLocaleString()}</strong>
            </div>
          </div>
          <p className="insights-hour">
            Latest completed hour · {summary.latestHourKey}
          </p>
          {summary.latestHourHadHighTraffic && (
            <div className="insights-flag">
              High traffic crossed the configured threshold.
            </div>
          )}
          <div className="insights-section-title">BUSIEST RECENT HOURS</div>
          {state.busyTimes.length ? (
            <ol className="insights-list">
              {state.busyTimes.map((h) => (
                <li key={h.hourKey}>
                  <span>{h.hourKey}</span>
                  <strong>
                    {Math.round(h.peakObservedFlights).toLocaleString()} peak
                  </strong>
                </li>
              ))}
            </ol>
          ) : (
            <p className="insights-empty">No hourly records yet.</p>
          )}
          <div className="insights-section-title">RECENT TRAFFIC FLAGS</div>
          {state.anomalies.length ? (
            <ul className="insights-list">
              {state.anomalies.slice(0, 4).map((item) => (
                <li key={`${item.eventType}-${item.occurredAt}`}>
                  <span>
                    {item.eventType === "HIGH_TRAFFIC"
                      ? "High traffic"
                      : "Unusual flight"}{" "}
                    · {item.hourKey}
                  </span>
                  <strong>{item.flightCount.toLocaleString()}</strong>
                </li>
              ))}
            </ul>
          ) : (
            <p className="insights-empty">No flagged traffic records.</p>
          )}
          <p className="insights-footnote">
            Traffic counts describe observed snapshots. Callsign prefixes are
            approximate.
          </p>
          <TrendChart hours={24} />
        </>
      )}
    </section>
  );
}

// ─── Small components ─────────────────────────────────────────────────────────

function Metric({ label, value, unit, icon }) {
  return (
    <div className="metric-card">
      <span className="metric-icon">{icon}</span>
      <div>
        <span className="metric-label">{label}</span>
        <strong>{value}</strong>
        <span className="metric-unit">{unit}</span>
      </div>
    </div>
  );
}
function Detail({ label, value }) {
  return (
    <div className="detail-item">
      <span>{label}</span>
      <strong>{value}</strong>
    </div>
  );
}

export default App;
