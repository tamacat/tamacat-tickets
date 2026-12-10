-- Stateless sessions (T-407, DESIGN.md 5.7): a session is a signed token in a cookie (JWT, HS256), so any
-- node can serve any request. The signing key of a user's tokens is derived from session.secret and the
-- user's random session_key below; replacing session_key (sign-out) ends every session of the user at once.
-- user_id refers to users.id; there is no foreign key, because Redmine deletes users without knowing this table.
create table ttkt_session_keys (
  user_id int not null primary key,
  session_key varbinary(32) not null,
  updated_at datetime(3) not null
);
