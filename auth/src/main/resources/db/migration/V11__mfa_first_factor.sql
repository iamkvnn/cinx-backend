-- The first factor of a paused sign-in (pwd or google) becomes the first amr value once the TOTP code is accepted.
ALTER TABLE mfa_challenge ADD COLUMN first_factor VARCHAR(20) NOT NULL DEFAULT 'pwd' AFTER device_name;
