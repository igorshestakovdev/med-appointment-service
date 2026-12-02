--liquibase formatted sql
--changeset uphill:002-postgres-constraints context:schema dbms:postgresql



-- Enable btree_gist so scalar equality (doctor_id/room_id) can combine with tstzrange overlap checks.
CREATE EXTENSION IF NOT EXISTS btree_gist;

-- Prevent double-booking the same doctor across overlapping [starts_at, ends_at) intervals.
ALTER TABLE appointment
    ADD CONSTRAINT excl_appointment_doctor_overlap
    EXCLUDE USING gist (doctor_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&);

-- Prevent double-booking the same room across overlapping [starts_at, ends_at) intervals.
ALTER TABLE appointment
    ADD CONSTRAINT excl_appointment_room_overlap
    EXCLUDE USING gist (room_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&);
