-- Article 298's cast: Amara has a phone and a laptop; Chidi and Dana have no connected device in the demo.
INSERT INTO users (user_id, name) VALUES
    ('u-2001', 'Amara'), ('u-2002', 'Bao'), ('u-2003', 'Chidi'), ('u-2004', 'Dana');
INSERT INTO devices (device_id, user_id) VALUES
    ('d-a1', 'u-2001'), ('d-a2', 'u-2001'), ('d-b1', 'u-2002'), ('d-c1', 'u-2003'), ('d-d1', 'u-2004');
INSERT INTO conversations (conversation_id, kind, title) VALUES
    ('c-4471', 'direct', NULL), ('c-5120', 'group', 'Saturday hike');
INSERT INTO members (conversation_id, user_id) VALUES
    ('c-4471', 'u-2001'), ('c-4471', 'u-2002'),
    ('c-5120', 'u-2001'), ('c-5120', 'u-2002'), ('c-5120', 'u-2003'), ('c-5120', 'u-2004');
