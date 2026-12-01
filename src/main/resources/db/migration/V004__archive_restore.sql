ALTER TABLE product_event DROP CHECK product_event_chk_1,ADD CONSTRAINT product_event_kind_restore CHECK(kind IN('CREATED','UPDATED','ARCHIVED','RESTORED'));
ALTER TABLE order_event DROP CHECK order_event_kind,ADD CONSTRAINT order_event_kind_restore CHECK(kind IN('CREATED','TRANSITION','REPRICED','ARCHIVED','RESTORED'));
