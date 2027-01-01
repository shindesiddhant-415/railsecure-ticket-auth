-- RailSecure v2 — Fictional Reference Data (Dakshin Rail Demo)
-- Invented stations, services, runs, legs, and controlled counter stock sheets.
-- Zero real railway data, logos, or credentials.

INSERT INTO stations (code, name, region) VALUES
    ('KVR', 'Kaveri Junction',  'South Demo Zone'),
    ('NRM', 'Narmada City',     'Central Demo Zone'),
    ('VDH', 'Vindhya Halt',     'Plateau Demo Zone'),
    ('GDP', 'Godavari Port',    'East Demo Zone'),
    ('SYE', 'Sahyadri East',    'West Demo Zone'),
    ('MLB', 'Malabar Bay',      'Coastal Demo Zone')
ON CONFLICT (code) DO NOTHING;

INSERT INTO services (service_code, service_name, service_type, origin_code, destination_code, coaches_json) VALUES
    ('DR-101', 'Kaveri Express (Demo)',   'RESERVED',   'KVR', 'GDP', '["C1","C2","C3"]'),
    ('DR-204', 'Sahyadri Mail (Demo)',    'RESERVED',   'SYE', 'MLB', '["C1","C2"]'),
    ('DR-501', 'Vindhya Commuter (Demo)', 'UNRESERVED', 'KVR', 'VDH', '["GEN"]')
ON CONFLICT (service_code) DO NOTHING;

INSERT INTO service_runs (run_id, service_code, journey_date, departure_at, arrival_at, status) VALUES
    ('DR-101-20270101', 'DR-101', DATE '2027-01-01', TIMESTAMPTZ '2027-01-01 06:00:00+00', TIMESTAMPTZ '2027-01-01 18:00:00+00', 'BOARDING'),
    ('DR-204-20270101', 'DR-204', DATE '2027-01-01', TIMESTAMPTZ '2027-01-01 08:30:00+00', TIMESTAMPTZ '2027-01-01 20:30:00+00', 'SCHEDULED'),
    ('DR-501-20270101', 'DR-501', DATE '2027-01-01', TIMESTAMPTZ '2027-01-01 04:00:00+00', TIMESTAMPTZ '2027-01-01 22:00:00+00', 'BOARDING')
ON CONFLICT (run_id) DO NOTHING;

INSERT INTO journey_legs (leg_id, run_id, leg_seq, from_code, to_code, departs_at, arrives_at) VALUES
    ('DR-101-20270101-L1', 'DR-101-20270101', 1, 'KVR', 'NRM', TIMESTAMPTZ '2027-01-01 06:00:00+00', TIMESTAMPTZ '2027-01-01 10:00:00+00'),
    ('DR-101-20270101-L2', 'DR-101-20270101', 2, 'NRM', 'VDH', TIMESTAMPTZ '2027-01-01 10:15:00+00', TIMESTAMPTZ '2027-01-01 13:45:00+00'),
    ('DR-101-20270101-L3', 'DR-101-20270101', 3, 'VDH', 'GDP', TIMESTAMPTZ '2027-01-01 14:00:00+00', TIMESTAMPTZ '2027-01-01 18:00:00+00'),
    ('DR-204-20270101-L1', 'DR-204-20270101', 1, 'SYE', 'KVR', TIMESTAMPTZ '2027-01-01 08:30:00+00', TIMESTAMPTZ '2027-01-01 14:00:00+00'),
    ('DR-204-20270101-L2', 'DR-204-20270101', 2, 'KVR', 'MLB', TIMESTAMPTZ '2027-01-01 14:20:00+00', TIMESTAMPTZ '2027-01-01 20:30:00+00'),
    ('DR-501-20270101-L1', 'DR-501-20270101', 1, 'KVR', 'VDH', TIMESTAMPTZ '2027-01-01 04:00:00+00', TIMESTAMPTZ '2027-01-01 22:00:00+00')
ON CONFLICT (leg_id) DO NOTHING;

-- Controlled demo stock sheets for counter-issued paper channel
INSERT INTO counter_stock (stock_serial, batch_code, status, reason)
SELECT
    'STK-D27-' || LPAD(gs::TEXT, 4, '0'),
    'BATCH-2027-A',
    'AVAILABLE',
    'Initial demo controlled stock'
FROM generate_series(1, 200) AS gs
ON CONFLICT (stock_serial) DO NOTHING;
