--liquibase formatted sql

--changeset uphill:003-seed-demo-data context:demo

-- Seed clinic specialties with standard consultation durations (in minutes).
INSERT INTO specialty (id, code, name, duration_minutes) VALUES
    (1, 'GENERAL_PRACTICE', 'General Practice', 30),
    (2, 'CARDIOLOGY', 'Cardiology', 30),
    (3, 'DERMATOLOGY', 'Dermatology', 20),
    (4, 'PEDIATRICS', 'Pediatrics', 30);


-- Seed clinic doctors assigned to their single specialty.
INSERT INTO doctor (id, name, specialty_id) VALUES
    (1, 'Dr. Ana Silva', 1),
    (2, 'Dr. João Santos', 1),
    (3, 'Dr. Beatriz Ferreira', 2),
    (4, 'Dr. Tiago Costa', 2),
    (5, 'Dr. Mariana Oliveira', 3),
    (6, 'Dr. Diogo Almeida', 4);


-- Seed consultation rooms and their supported specialties.
INSERT INTO room (id, code) VALUES
    (1, 'ROOM-101'),
    (2, 'ROOM-102'),
    (3, 'ROOM-201'),
    (4, 'ROOM-202');


INSERT INTO room_specialty (room_id, specialty_id) VALUES
    (1, 1),
    (1, 4),
    (2, 1),
    (2, 3),
    (3, 2),
    (4, 2),
    (4, 3),
    (4, 4);



--changeset uphill:004-seed-sequences context:demo dbms:postgresql

-- Advance PostgreSQL identity sequences past seeded IDs so subsequent inserts do not collide.
SELECT setval(pg_get_serial_sequence('specialty', 'id'), (SELECT COALESCE(MAX(id), 1) FROM specialty));
SELECT setval(pg_get_serial_sequence('doctor', 'id'), (SELECT COALESCE(MAX(id), 1) FROM doctor));
SELECT setval(pg_get_serial_sequence('room', 'id'), (SELECT COALESCE(MAX(id), 1) FROM room));
