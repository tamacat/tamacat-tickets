alter table `ttkt_sample` add column note2 varchar(10);
update ttkt_sample set note2 = 'n' where id = 1;
