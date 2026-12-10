alter table chat_sessions add column context_product_id uuid references insurance_products(id);
