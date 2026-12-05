// D-13 demonstration farm areas on the admin map: made-up polygons, coloured per farm, with a farm
// card and an impact zone. Not real farms (labelled "simulated" everywhere); they never feed outbreak
// counting or alerts. Data: the Convex table demoFarmAreas (backend/convex/demoFarmAreas.ts).
import { useEffect, useRef } from 'react';
import { useMap } from 'react-leaflet';
import L from 'leaflet';
import { diseaseLabel } from '../labels';
import { strokeFor, type Theme } from '../heatmap';
import {
  IMPACT_RADII_M,
  type DemoFarmArea,
  type FarmDisease,
  type FarmLevel,
  type ImpactZoneSummary,
} from '../farmAreaProximity';

/** Below this zoom a demo area (under 300 m across) is drawn as a dot at its centre. */
export const FARM_POLYGON_MIN_ZOOM = 13;
/** Credit shown in the map's attribution while the layer is on (THIRD_PARTY_NOTICES.md). */
export const DEMO_FARM_ATTRIBUTION =
  'Farm areas: <strong>simulated (demo)</strong>, placed with ESA WorldCover 2021 (CC BY 4.0)';

const NO_LEVEL_FILL: Record<Theme, string> = { light: '#f3efe4', dark: '#cfc9b8' };
const NO_LEVEL_LINE = '#6b6a5c';
const LEVEL_Z: Record<FarmLevel, number> = { severe: 4, moderate: 3, review: 2, mild: 1 };

export type FarmStyleInputs = {
  levels: ReadonlyMap<string, FarmLevel | null>;
  heatOn: boolean;
  theme: Theme;
  satellite: boolean;
  selectedId: string | null;
  zoneIds: ReadonlySet<string>;
  tierColor: Record<string, string>;
};

function farmStyle(id: string, s: FarmStyleInputs): L.PathOptions {
  const level = s.heatOn ? s.levels.get(id) ?? null : null;
  const fill = level ? s.tierColor[level] : NO_LEVEL_FILL[s.theme];
  const base: L.PathOptions = level
    ? { fill: true, fillColor: fill, fillOpacity: 0.85, color: strokeFor(fill, s.theme), weight: 1, opacity: 1,
        dashArray: level === 'review' ? '3 2' : undefined }
    : { fill: true, fillColor: fill, fillOpacity: 0.55, color: s.satellite ? '#f6f3ea' : NO_LEVEL_LINE, weight: 1, opacity: 0.9, dashArray: undefined };
  const accent = s.satellite ? '#ffd60a' : '#1a56db';
  if (id === s.selectedId) return { ...base, color: accent, weight: 3, opacity: 1, dashArray: undefined };
  if (s.zoneIds.has(id)) return { ...base, color: accent, weight: 2, opacity: 1, dashArray: undefined };
  return base;
}

/**
 * The demo farm layer (inside the MapContainer). Polygons from zoom FARM_POLYGON_MIN_ZOOM, dots
 * below it; the impact-zone circle when a radius is picked. Drawn in the map's own canvas after the
 * barangays, so a click on a farm selects it and a click elsewhere still opens the barangay popup.
 */
export function DemoFarmLayer({
  areas,
  style,
  zone,
  onSelect,
  credit = true,
}: {
  areas: readonly DemoFarmArea[];
  /** Show the WorldCover credit (only while demo areas are on the map). */
  credit?: boolean;
  style: FarmStyleInputs;
  zone: { center: L.LatLngExpression; radiusM: number } | null;
  onSelect: (areaId: string) => void;
}) {
  const map = useMap();
  const styleRef = useRef(style);
  styleRef.current = style;
  const onSelectRef = useRef(onSelect);
  onSelectRef.current = onSelect;
  const polygonsRef = useRef<L.GeoJSON | null>(null);
  const dotsRef = useRef<L.LayerGroup | null>(null);

  // Build both representations once per data load; show the one that suits the zoom.
  useEffect(() => {
    const select = (id: string) => (e: L.LeafletMouseEvent) => {
      L.DomEvent.stopPropagation(e);
      onSelectRef.current(id);
    };
    const polygons = L.geoJSON(
      {
        type: 'FeatureCollection',
        features: areas.map((a) => ({
          type: 'Feature',
          properties: { areaId: a.areaId },
          geometry: { type: 'Polygon', coordinates: a.coordinates },
        })),
      } as GeoJSON.FeatureCollection,
      {
        style: (f) => farmStyle(f?.properties.areaId, styleRef.current),
        onEachFeature: (f, layer) => {
          layer.on('click', select(f.properties.areaId));
          layer.bindTooltip('Simulated farm area (demo)', { sticky: true, direction: 'top' });
        },
      },
    );
    const dots = L.layerGroup(areas.map((a) => {
      const dot = L.circleMarker([a.centerLat, a.centerLng], { radius: 4, ...farmStyle(a.areaId, styleRef.current) });
      (dot as any).areaId = a.areaId;
      dot.on('click', select(a.areaId));
      return dot;
    }));
    polygonsRef.current = polygons;
    dotsRef.current = dots;

    const sync = () => {
      const showPolygons = map.getZoom() >= FARM_POLYGON_MIN_ZOOM;
      const [on, off] = showPolygons ? [polygons, dots] : [dots, polygons];
      if (map.hasLayer(off)) map.removeLayer(off);
      if (!map.hasLayer(on)) on.addTo(map);
    };
    sync();
    map.on('zoomend', sync);
    return () => {
      map.off('zoomend', sync);
      polygons.remove();
      dots.remove();
      polygonsRef.current = null;
      dotsRef.current = null;
    };
  }, [map, areas]);

  // Restyle in place when levels, filters, theme or the selection change.
  const { levels, heatOn, theme, satellite, selectedId, zoneIds } = style;
  useEffect(() => {
    polygonsRef.current?.eachLayer((l: any) => {
      l.setStyle(farmStyle(l.feature.properties.areaId, styleRef.current));
      // Highest levels drawn last, so a red farm is never hidden under a neighbour's outline.
    });
    const dots: any[] = [];
    dotsRef.current?.eachLayer((l: any) => {
      l.setStyle({ radius: 4, ...farmStyle(l.areaId, styleRef.current) });
      dots.push(l);
    });
    const rank = (id: string) => (id === selectedId ? 9 : zoneIds.has(id) ? 8 : LEVEL_Z[(heatOn && levels.get(id)) || 'mild'] ?? 0);
    dots.sort((a, b) => rank(a.areaId) - rank(b.areaId)).forEach((d) => map.hasLayer(d) && d.bringToFront());
    // Keep the farms above barangay outlines that a search highlight brought to the front.
    if (polygonsRef.current && map.hasLayer(polygonsRef.current)) polygonsRef.current.bringToFront();
  }, [map, levels, heatOn, theme, satellite, selectedId, zoneIds]);

  // The impact-zone circle (a distance check, not a prediction).
  useEffect(() => {
    if (!zone) return;
    const circle = L.circle(zone.center, {
      radius: zone.radiusM,
      color: satellite ? '#ffd60a' : '#1a56db',
      weight: 2,
      dashArray: '6 5',
      fillOpacity: 0.06,
      interactive: false,
    }).addTo(map);
    return () => {
      circle.remove();
    };
  }, [map, zone?.radiusM, zone && String(zone.center), satellite]);

  // Credit WorldCover while the layer is on.
  useEffect(() => {
    if (!credit) return;
    map.attributionControl?.addAttribution(DEMO_FARM_ATTRIBUTION);
    return () => {
      map.attributionControl?.removeAttribution(DEMO_FARM_ATTRIBUTION);
    };
  }, [map, credit]);

  return null;
}

const LEVEL_LABEL: Record<FarmLevel, string> = { severe: 'Severe', moderate: 'Moderate', review: 'Under review', mild: 'Mild' };

function radiusLabel(m: number) {
  return m >= 1000 ? `${m / 1000} km` : `${m} m`;
}

function distanceLabel(m: number) {
  return m === 0 ? 'touching' : m < 1000 ? `${Math.round(m / 10) * 10} m` : `${(m / 1000).toFixed(1)} km`;
}

function areaHaLabel(ha: number) {
  return ha >= 1 ? `${ha.toFixed(2)} ha` : `${Math.round(ha * 10_000).toLocaleString()} m²`;
}

function sharedLabel(daysAgo: number) {
  return daysAgo === 0 ? 'today' : daysAgo === 1 ? 'yesterday' : `${daysAgo} days ago`;
}

/**
 * The selected demo farm's card, over the map's top-left corner: its diseases and their levels, then
 * the impact zone. No radius is picked until the admin chooses one (no hazard default, D-13).
 */
export function FarmCard({
  area,
  diseases,
  radiusM,
  onRadius,
  zone,
  onSelectFarm,
  onClose,
}: {
  area: DemoFarmArea;
  diseases: FarmDisease[];
  radiusM: number | null;
  onRadius: (m: number | null) => void;
  zone: ImpactZoneSummary | null;
  onSelectFarm: (areaId: string) => void;
  onClose: () => void;
}) {
  const current = diseases.filter((d) => d.level);
  const past = diseases.filter((d) => !d.level);
  return (
    <aside className="farm-card" aria-label={area.walked ? 'Walked farm' : 'Simulated farm area'}>
      <div className="farm-card-header">
        {area.walked ? (
          <div>
            <div className="farm-card-tag">Walked farm (GPS)</div>
            <div className="map-popup-title">{area.walked.name}</div>
            <div className="map-popup-sub">
              {area.walked.ownerName} · {area.barangay}, {area.municipality} · {areaHaLabel(area.areaHa)}
              <br />
              {area.walked.pointCount} GPS points
              {area.walked.recordedAt != null && <> · walked {new Date(area.walked.recordedAt).toLocaleString()}</>}
            </div>
          </div>
        ) : (
          <div>
            <div className="farm-card-tag">Simulated farm area (demo)</div>
            <div className="map-popup-title">{area.barangay}</div>
            <div className="map-popup-sub">{area.municipality} · {area.areaHa.toFixed(2)} ha · {area.areaId}</div>
          </div>
        )}
        <button type="button" className="icon-btn icon-btn-sm" aria-label="Close farm card" onClick={onClose}>&times;</button>
      </div>

      <hr className="map-popup-rule" />
      {current.length === 0 ? (
        <p className="map-popup-muted">No disease shared from this farm in the last 7 days.</p>
      ) : (
        current.map((d) => (
          <div key={d.diseaseCode} className="farm-card-disease">
            <div className="map-popup-row">
              <strong>{diseaseLabel(d.diseaseCode)}</strong>
              <span className={`map-popup-level ${d.level}`}>{LEVEL_LABEL[d.level!]}</span>
            </div>
            <div className="farm-card-meta">
              {d.levelSource === 'barangay'
                ? 'Level of this disease in the barangay'
                : area.walked
                  ? 'Shared from this farm (no level in the barangay yet)'
                  : 'Sample level (no real level in the barangay yet)'}
              <br />
              {d.count} report{d.count === 1 ? '' : 's'} · AI confidence {Math.round(d.confidence * 100)}% ·{' '}
              {d.verifiedBy === 'admin' ? 'verified by an admin' : 'auto-verified'} · shared {sharedLabel(d.daysAgo)}
            </div>
          </div>
        ))
      )}
      {past.map((d) => (
        <p key={`past-${d.diseaseCode}`} className="farm-card-meta map-popup-muted">
          {diseaseLabel(d.diseaseCode)} shared {sharedLabel(d.daysAgo)} · no longer counted
        </p>
      ))}

      <hr className="map-popup-rule" />
      <div className="farm-card-zone">
        <strong>Impact zone</strong>
        <div className="map-filter-chips" role="group" aria-label="Impact zone radius">
          {IMPACT_RADII_M.map((m) => (
            <button
              key={m}
              type="button"
              className="map-filter-chip"
              aria-pressed={radiusM === m}
              onClick={() => onRadius(radiusM === m ? null : m)}
            >
              {radiusLabel(m)}
            </button>
          ))}
        </div>
        {zone ? (
          <>
            <p className="farm-card-meta">
              <strong>{zone.farms.length}</strong> other farm area{zone.farms.length === 1 ? '' : 's'} within{' '}
              {radiusLabel(zone.radiusM)}, {zone.farms.filter((f) => f.level).length} with a disease shared ·{' '}
              {zone.verifiedReportsInZone} real verified report{zone.verifiedReportsInZone === 1 ? '' : 's'} (28 days) inside the circle
            </p>
            {zone.barangays.length > 0 && (
              <table className="farm-card-table">
                <thead>
                  <tr><th>Barangay</th><th>Farms</th><th>With disease</th><th>Level</th></tr>
                </thead>
                <tbody>
                  {zone.barangays.map((b) => (
                    <tr key={`${b.barangay}||${b.municipality}`}>
                      <td>{b.barangay}<span className="farm-card-muni">{b.municipality}</span></td>
                      <td>{b.farmAreaCount}</td>
                      <td>{b.farmsWithDisease}</td>
                      <td>{b.level ? <span className={`map-popup-level ${b.level}`}>{LEVEL_LABEL[b.level]}</span> : '–'}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
            {zone.farms.length > 0 && (
              <ul className="farm-card-nearest">
                {zone.farms.slice(0, 5).map((f) => (
                  <li key={f.area.areaId}>
                    <button type="button" className="link-btn" onClick={() => onSelectFarm(f.area.areaId)}>
                      {f.area.walked ? `${f.area.walked.name} (walked)` : f.area.barangay}, {distanceLabel(f.distanceM)}
                    </button>
                    {f.level && <span className={`map-popup-level ${f.level}`}>{LEVEL_LABEL[f.level]}</span>}
                  </li>
                ))}
              </ul>
            )}
            <p className="farm-card-meta map-popup-muted">A distance check across barangay lines, not a prediction of spread.</p>
          </>
        ) : (
          <p className="farm-card-meta map-popup-muted">Pick a radius to list the farms around this one.</p>
        )}
      </div>
    </aside>
  );
}
