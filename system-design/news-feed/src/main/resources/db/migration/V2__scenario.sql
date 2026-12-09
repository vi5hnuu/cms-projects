-- The people of article 295, a small page and a big page, for the README walkthrough.
INSERT INTO users VALUES ('u-1001', 'Mira'), ('u-1002', 'Tomás'), ('u-1003', 'Jun'),
                         ('u-1004', 'Ola'), ('u-1005', 'Ren');
WITH pairs(a, b) AS (VALUES ('u-1001', 'u-1002'), ('u-1001', 'u-1003'), ('u-1001', 'u-1005'))
INSERT INTO friendships SELECT a, b FROM pairs UNION ALL SELECT b, a FROM pairs;
INSERT INTO lists VALUES (1, 'u-1001', 'close friends');
INSERT INTO list_members VALUES (1, 'u-1002');
INSERT INTO blocks VALUES ('u-1001', 'u-1005');            -- Mira blocked Ren, still friends on paper

-- Riverside Bakery: two followers, so its posts are pushed.
INSERT INTO pages VALUES ('p-2001', 'Riverside Bakery', 2, false, NULL);
INSERT INTO follows VALUES ('u-1002', 'p-2001'), ('u-1003', 'p-2001');

-- City Weather: 150,000 followers (Tomás and 149,999 generated users), above the 100,000 threshold,
-- so its posts are pulled at read time and never copied into followers' feeds.
INSERT INTO users SELECT 'u-f' || lpad(i::text, 6, '0'), 'Follower ' || i FROM generate_series(1, 149999) i;
INSERT INTO pages VALUES ('p-3001', 'City Weather', 150000, true, NULL);
INSERT INTO follows SELECT user_id, 'p-3001' FROM users WHERE user_id LIKE 'u-f%';
INSERT INTO follows VALUES ('u-1002', 'p-3001');
