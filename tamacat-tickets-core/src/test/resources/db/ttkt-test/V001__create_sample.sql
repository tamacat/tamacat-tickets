-- create ttkt_sample; with a ';' inside a string
create table ttkt_sample (id bigint not null primary key, note varchar(50) default 'x;y');
/* block
   comment; */
insert into ttkt_sample (id) values (1);
create index idx_ttkt_sample_note on ttkt_sample (note);
