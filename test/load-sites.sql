-- Run in each independent test site's database after the operator publishes an event and an item.
-- Use the selected slug, event_id and item_id as the matching k6 target's arguments.
SELECT s.slug, e.title, e.id AS event_id, i.name, i.id AS item_id,
       inv.total_qty - inv.held_qty - inv.sold_qty AS available_qty, i.max_per_order
FROM site s
JOIN sales_event e ON e.site_id = s.id
JOIN sale_item i ON i.event_id = e.id
JOIN inventory inv ON inv.sale_item_id = i.id
WHERE s.publication_state = 'PUBLISHED' AND i.status = 'ACTIVE'
  AND e.open_at <= statement_timestamp() AND e.close_at > statement_timestamp()
  AND inv.held_qty + inv.sold_qty < inv.total_qty
ORDER BY e.open_at, e.id, i.external_ref;
