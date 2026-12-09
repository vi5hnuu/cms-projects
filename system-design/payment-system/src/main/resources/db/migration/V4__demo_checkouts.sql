-- Demo checkouts for the README walkthrough (article 343's buyer 3307 and checkout chk_8F3K2W:
-- a trumpet from seller 118 and pickups from seller 131).
INSERT INTO checkout VALUES ('chk_8F3K2W', 3307, 'EUR'), ('chk_4M9Q1Z', 3307, 'EUR'), ('chk_7T5N3C', 4410, 'EUR');
INSERT INTO checkout_item VALUES
  ('ord_5521', 'chk_8F3K2W', 118, 42000),
  ('ord_5522', 'chk_8F3K2W', 131,  6500),
  ('ord_5530', 'chk_4M9Q1Z', 131,  7900),
  ('ord_5541', 'chk_7T5N3C', 118, 12900);
