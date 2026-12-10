-- Passkeys (T-403, DESIGN.md 5.7). Redmine has none; these tables are tamacat-tickets' own.
-- user_id refers to users.id; there is no foreign key, because Redmine deletes users without knowing these tables
-- (a passkey of a user who is gone signs nobody in; tamacat-tickets deletes them with the user).

-- the user handle given to authenticators: random, not the numeric user id
create table ttkt_passkey_users (
  user_id int not null primary key,
  user_handle varbinary(64) not null,
  created_at datetime(3) not null
);
create unique index idx_ttkt_passkey_users_handle on ttkt_passkey_users (user_handle);

-- credential_id: as returned by the authenticator (unique across all users)
-- public_key: COSE key; algorithm: COSE algorithm (-7 ES256, -8 EdDSA, -257 RS256)
-- sign_count: last signature counter (0 for synced passkeys)
create table ttkt_user_passkeys (
  id bigint not null auto_increment primary key,
  user_id int not null,
  credential_id varbinary(1023) not null,
  public_key varbinary(2048) not null,
  algorithm int not null,
  sign_count bigint not null,
  name varchar(100) not null,
  transports varchar(200) null,
  backup_eligible tinyint(1) not null,
  backed_up tinyint(1) not null,
  created_at datetime(3) not null,
  last_used_at datetime(3) null
);
create unique index idx_ttkt_user_passkeys_credential on ttkt_user_passkeys (credential_id);
create index idx_ttkt_user_passkeys_user on ttkt_user_passkeys (user_id);
