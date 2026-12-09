-- Audit log (T-307, DESIGN.md 6): administration changes and authentication events.
-- user_id refers to users.id; there is no foreign key, because Redmine deletes users without knowing this table.
-- detail is a small JSON object without secrets (no passwords, codes or tokens).
create table ttkt_audit_log (
  id bigint not null auto_increment primary key,
  occurred_at datetime(3) not null,
  user_id int null,
  login varchar(255) null,
  remote_ip varchar(45) null,
  category varchar(20) not null,
  action varchar(100) not null,
  target_type varchar(40) null,
  target_id varchar(255) null,
  result varchar(10) not null,
  detail varchar(2000) null
);
create index idx_ttkt_audit_log_time on ttkt_audit_log (occurred_at);
create index idx_ttkt_audit_log_user on ttkt_audit_log (user_id, occurred_at);
