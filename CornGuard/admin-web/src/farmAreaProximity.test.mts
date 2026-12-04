// Unit tests for the D-13 farm level and impact-zone helpers. Run: npm test
import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  IMPACT_RADII_M,
  distanceToPolygonM,
  farmDiseases,
  farmLevel,
  haversineM,
  impactZone,
  type DemoFarmArea,
  type DemoReport,
} from './farmAreaProximity.ts';

// Metres per degree on the sphere the module uses (haversine, mean Earth radius).
const M_PER_DEG_LAT = 111_195;

/** A square demo area of `sideM` metres whose south-west corner is `eastM` east of (125.0, 8.0). */
function square(id: string, eastM: number, opts: Partial<DemoFarmArea> = {}, sideM = 100): DemoFarmArea {
  const mPerDegLng = M_PER_DEG_LAT * Math.cos((8 * Math.PI) / 180);
  const x0 = 125 + eastM / mPerDegLng, x1 = 125 + (eastM + sideM) / mPerDegLng;
  const y0 = 8, y1 = 8 + sideM / M_PER_DEG_LAT;
  return {
    areaId: id,
    barangay: 'A',
    municipality: 'Town',
    areaHa: 1,
    cropPct: 100,
    centerLat: (y0 + y1) / 2,
    centerLng: (x0 + x1) / 2,
    coordinates: [[[x0, y0], [x1, y0], [x1, y1], [x0, y1], [x0, y0]]],
    reports: [],
    ...opts,
  };
}

const report = (diseaseCode: string, sampleLevel: DemoReport['sampleLevel']): DemoReport =>
  ({ diseaseCode, count: 1, confidence: 0.8, daysAgo: 1, verifiedBy: 'auto', sampleLevel });

test('radii are the four D-13 values', () => {
  assert.deepEqual([...IMPACT_RADII_M], [500, 1000, 2000, 5000]);
});

test('haversine: 0.01° of latitude is 1,112 m', () => {
  const d = haversineM({ lat: 8, lng: 125 }, { lat: 8.01, lng: 125 });
  assert.ok(Math.abs(d - 1112) < 1, String(d));
});

test('distance to polygon: 0 inside, edge distance outside', () => {
  const a = square('x', 0);
  assert.equal(distanceToPolygonM({ lat: a.centerLat, lng: a.centerLng }, a.coordinates), 0);
  // 200 m due west of the west edge.
  const west = { lat: a.centerLat, lng: 125 - 200 / (M_PER_DEG_LAT * Math.cos((8 * Math.PI) / 180)) };
  const d = distanceToPolygonM(west, a.coordinates);
  assert.ok(Math.abs(d - 200) < 2, String(d));
});

test('farm level: real barangay level wins over the sample level (option A)', () => {
  const area = square('x', 0, { reports: [report('common_rust', 'mild'), report('gray_leaf_spot', 'moderate')] });
  const real = new Map([['A||Town||common_rust', 'severe']]);
  const ds = farmDiseases(area, real);
  assert.deepEqual(ds.map((d) => [d.diseaseCode, d.level, d.levelSource]), [
    ['common_rust', 'severe', 'barangay'],
    ['gray_leaf_spot', 'moderate', 'sample'],
  ]);
  assert.equal(farmLevel(ds), 'severe');
  assert.equal(farmLevel(ds, (d) => d.diseaseCode === 'gray_leaf_spot'), 'moderate');
});

test('farm level: a past-only farm has no level; review ranks between moderate and mild', () => {
  assert.equal(farmLevel(farmDiseases(square('x', 0, { reports: [report('common_rust', 'past')] }), new Map())), null);
  const ds = farmDiseases(square('y', 0, { reports: [report('common_rust', 'mild'), report('gray_leaf_spot', 'review')] }), new Map());
  assert.equal(farmLevel(ds), 'review');
});

test('impact zone: crosses barangay and municipal lines, nearest first, origin excluded', () => {
  const origin = square('o', 0, { reports: [report('common_rust', 'severe')] });
  const areas = [
    origin,
    square('near', 300, { barangay: 'B', municipality: 'Other town', reports: [report('common_rust', 'moderate')] }),
    square('mid', 1500),
    square('far', 6000),
  ];
  const zone = impactZone({
    origin: { kind: 'farm_area', id: 'o', point: { lat: origin.centerLat, lng: origin.centerLng } },
    radiusM: 2000,
    areas,
    real: new Map([['A||Town||gray_leaf_spot', 'moderate']]),
    reports: [{ latitude: origin.centerLat, longitude: origin.centerLng }, { latitude: 9, longitude: 125 }],
  });
  assert.deepEqual(zone.farms.map((f) => f.area.areaId), ['near', 'mid']);
  assert.ok(Math.abs(zone.farms[0].distanceM - 250) < 3, String(zone.farms[0].distanceM));
  assert.deepEqual(zone.barangays, [
    { barangay: 'B', municipality: 'Other town', farmAreaCount: 1, farmsWithDisease: 1, level: null },
    { barangay: 'A', municipality: 'Town', farmAreaCount: 1, farmsWithDisease: 0, level: 'moderate' },
  ]);
  assert.equal(zone.verifiedReportsInZone, 1);
});

test('impact zone: an area counts when any part is inside the circle', () => {
  // Centre 550 m away, near edge 500 m away (100 m square starting 500 m east of the origin point).
  const zone = impactZone({
    origin: { kind: 'own_farm_pin', point: { lat: 8 + 50 / M_PER_DEG_LAT, lng: 125 } },
    radiusM: 500,
    areas: [square('edge', 499)],
    real: new Map(),
  });
  assert.deepEqual(zone.farms.map((f) => f.area.areaId), ['edge']);
});
