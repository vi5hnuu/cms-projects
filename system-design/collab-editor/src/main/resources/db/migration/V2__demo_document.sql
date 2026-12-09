-- The runbook from articles 352-353, with its first sentence already stored as update 1.
-- Its 51 characters have the IDs (1, priya-laptop) to (51, priya-laptop).
INSERT INTO documents VALUES ('d-runbook', 'Runbook: rotate TLS certificates', 0, 1);
INSERT INTO doc_updates VALUES ('d-runbook', 1, 'priya', 'p-0', 0,
  '{"ops":[{"insert":"Request the new certificate two weeks before expiry","id":[1,"priya-laptop"],"after":null}]}');
INSERT INTO client_ids VALUES ('priya-laptop', 'priya');
INSERT INTO doc_members VALUES ('d-runbook', 'priya', 'editor'), ('d-runbook', 'lukas', 'editor'),
                               ('d-runbook', 'wen', 'viewer');
