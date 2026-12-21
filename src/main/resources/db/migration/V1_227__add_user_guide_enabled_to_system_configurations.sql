-- V1_226: First-time user guide switch. Off by default for every organisation.
ALTER TABLE system_configurations ADD COLUMN IF NOT EXISTS user_guide_enabled BOOLEAN NOT NULL DEFAULT FALSE;
