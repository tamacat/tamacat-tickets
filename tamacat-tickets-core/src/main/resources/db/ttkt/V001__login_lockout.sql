-- Sign-in lockout (T-009, DESIGN.md 5.7). Redmine has no lockout; these tables are tamacat-tickets' own.
-- user_id refers to users.id; there is no foreign key, because Redmine deletes users without knowing these tables.

-- consecutive wrong passwords per account, and the lock
create table ttkt_login_failures (
  user_id int not null primary key,
  failure_count int not null,
  locked_until datetime null,
  updated_at datetime(3) not null
);

-- sign-in attempts (kept 7 days): failures per client address
create table ttkt_login_attempts (
  id bigint not null auto_increment primary key,
  login varchar(255) not null,
  client_ip varchar(45) null,
  success tinyint(1) not null,
  attempted_at datetime(3) not null
);
create index idx_ttkt_login_attempts_ip on ttkt_login_attempts (client_ip, attempted_at);
create index idx_ttkt_login_attempts_at on ttkt_login_attempts (attempted_at);
