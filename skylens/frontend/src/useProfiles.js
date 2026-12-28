import { useCallback, useEffect, useState } from 'react';

const STORAGE_KEY = 'skylens_profiles';
const MAX_PROFILES = 10;

function load() {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return { active: null, profiles: [] };
    const parsed = JSON.parse(raw);
    return {
      active: typeof parsed.active === 'string' ? parsed.active : null,
      profiles: Array.isArray(parsed.profiles) ? parsed.profiles : [],
    };
  } catch {
    return { active: null, profiles: [] };
  }
}

function save(state) {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(state));
  } catch {
    // localStorage quota exceeded or unavailable — silent fail
  }
}

/**
 * Manages named watch-zone profiles persisted in localStorage.
 *
 * A profile shape: { id: string, name: string, latitude: number, longitude: number, radiusKm: number }
 */
export function useProfiles() {
  const [state, setState] = useState(load);

  // Persist on every change
  useEffect(() => {
    save(state);
  }, [state]);

  const saveProfile = useCallback((name, zone) => {
    if (!name?.trim()) return;
    setState((prev) => {
      const existing = prev.profiles.find((p) => p.name.toLowerCase() === name.trim().toLowerCase());
      if (existing) {
        // Update in-place
        const updated = prev.profiles.map((p) =>
          p.id === existing.id ? { ...p, ...zone, name: name.trim() } : p
        );
        return { ...prev, profiles: updated };
      }
      if (prev.profiles.length >= MAX_PROFILES) return prev; // silent cap
      const newProfile = {
        id: `${Date.now()}-${Math.random().toString(36).slice(2, 7)}`,
        name: name.trim(),
        latitude: zone.latitude,
        longitude: zone.longitude,
        radiusKm: zone.radiusKm,
      };
      return { ...prev, profiles: [...prev.profiles, newProfile], active: newProfile.id };
    });
  }, []);

  const deleteProfile = useCallback((id) => {
    setState((prev) => ({
      profiles: prev.profiles.filter((p) => p.id !== id),
      active: prev.active === id ? null : prev.active,
    }));
  }, []);

  const setActive = useCallback((id) => {
    setState((prev) => ({ ...prev, active: id }));
  }, []);

  const activeProfile = state.profiles.find((p) => p.id === state.active) ?? null;

  return {
    profiles: state.profiles,
    activeProfile,
    activeId: state.active,
    saveProfile,
    deleteProfile,
    setActive,
  };
}
