-- Channel defaults from article 292. One change: a sign-in code goes by SMS here,
-- so security texts are locked on (a code must never be blockable).
INSERT INTO channel_defaults VALUES
  ('order_updates', 'push', true, true), ('order_updates', 'sms', false, true), ('order_updates', 'email', true, true),
  ('offers', 'push', false, true), ('offers', 'email', false, true), ('offers', 'sms', false, true),
  ('security', 'push', true, false), ('security', 'email', true, false), ('security', 'sms', true, false);

-- The two customers of article 292.
INSERT INTO users VALUES ('c-7302', 'de-DE', 'Europe/Berlin', '21:00', '07:00'),
                         ('c-8150', 'en-US', 'America/Chicago', NULL, NULL);
INSERT INTO contacts (user_id, channel, address, status) VALUES
  ('c-7302', 'push', 'apns:7f3a', 'active'), ('c-7302', 'push', 'apns:19bc', 'invalid'),
  ('c-7302', 'email', 'ana@example.com', 'active'),
  ('c-8150', 'sms', '+13125550148', 'active'), ('c-8150', 'email', 'ben@example.org', 'active');
INSERT INTO preferences VALUES
  ('c-7302', 'offers', 'push', false, 'app', '2026-11-01Z'), ('c-7302', 'offers', 'email', true, 'app', '2026-11-01Z'),
  ('c-8150', 'order_updates', 'sms', true, 'app', '2026-11-01Z'), ('c-8150', 'security', 'email', false, 'app', '2026-11-01Z');

-- Demo customers whose addresses make the fake providers misbehave (see FakeProvider).
INSERT INTO users VALUES ('c-flaky', 'en', 'UTC', NULL, NULL), ('c-gone', 'en', 'UTC', NULL, NULL),
                         ('c-stop', 'en', 'UTC', NULL, NULL), ('c-bad', 'en', 'UTC', NULL, NULL),
                         ('c-timeout', 'en', 'UTC', NULL, NULL), ('c-lost', 'en', 'UTC', NULL, NULL);
INSERT INTO contacts (user_id, channel, address) VALUES
  ('c-flaky', 'sms', '+15550100-flaky'), ('c-stop', 'sms', '+15550101-stop'),
  ('c-gone', 'push', 'fcm:gone-55'), ('c-gone', 'sms', '+15550102'),
  ('c-bad', 'push', 'fcm:bad-66'),
  ('c-timeout', 'sms', '+15550103-timeout'), ('c-lost', 'email', 'lost@example.net');
INSERT INTO preferences VALUES
  ('c-gone', 'order_updates', 'sms', true, 'app', '2026-11-01Z'), ('c-stop', 'order_updates', 'sms', true, 'app', '2026-11-01Z'),
  ('c-lost', 'offers', 'email', true, 'app', '2026-11-01Z');
