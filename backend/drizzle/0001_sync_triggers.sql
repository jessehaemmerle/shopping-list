-- Delta sync and optimistic locking for list_items (SPEC §5.4).
-- change_xid: id of the writing transaction; the API cursor is the xmin of
-- the reader's snapshot, so `change_xid >= cursor` never misses late commits.
-- version: increases on every change, whoever writes.
CREATE OR REPLACE FUNCTION list_items_before_write() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  NEW.change_xid := pg_current_xact_id();
  NEW.updated_at := now();
  IF TG_OP = 'UPDATE' THEN
    NEW.version := OLD.version + 1;
  END IF;
  RETURN NEW;
END;
$$;
--> statement-breakpoint
CREATE TRIGGER list_items_before_write
BEFORE INSERT OR UPDATE ON list_items
FOR EACH ROW EXECUTE FUNCTION list_items_before_write();
--> statement-breakpoint
-- Tombstones for deleted items (also when a list is deleted by cascade).
CREATE OR REPLACE FUNCTION list_items_after_delete() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO deleted_list_items (id, list_id, change_xid, deleted_at)
  VALUES (OLD.id, OLD.list_id, pg_current_xact_id(), now())
  ON CONFLICT (id) DO UPDATE SET change_xid = EXCLUDED.change_xid, deleted_at = EXCLUDED.deleted_at;
  RETURN OLD;
END;
$$;
--> statement-breakpoint
CREATE TRIGGER list_items_after_delete
AFTER DELETE ON list_items
FOR EACH ROW EXECUTE FUNCTION list_items_after_delete();
