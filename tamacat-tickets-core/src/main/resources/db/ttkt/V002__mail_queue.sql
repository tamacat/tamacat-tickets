-- Notification mails waiting to be sent (T-303, DESIGN.md 5.21). Redmine sends from an in-process
-- queue that is lost at restart; tamacat-tickets keeps the queue here so mails survive a restart.
-- user_id refers to users.id; there is no foreign key, because Redmine deletes users without knowing this table.
create table ttkt_mail_queue (
  id bigint not null auto_increment primary key,
  event varchar(40) not null,
  user_id int null,
  recipients text not null,
  sender varchar(500) not null,
  subject varchar(1000) not null,
  headers text not null,
  body_text mediumtext not null,
  body_html mediumtext null,
  status varchar(10) not null,
  attempts int not null,
  next_attempt_at datetime(3) not null,
  last_error varchar(1000) null,
  created_at datetime(3) not null,
  sent_at datetime(3) null
);
create index idx_ttkt_mail_queue_due on ttkt_mail_queue (status, next_attempt_at);
