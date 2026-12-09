-- Load-test data (T-309) for a DISPOSABLE copy of a Redmine 7.0.3 database: never run it on a
-- database in use. Adds 20 public projects (identifier load01..load20) with 5,000 issues each
-- (100,000), 3 journals per issue with a detail (300,000), 50,000 time entries and 2,000 wiki pages
-- (load01). Every user with id 2..99 of type 'User' becomes a member of each project with the role
-- @role (set it below). IDs start at 1,000,000 so the data can be told apart.
--
-- Needs: trackers 1..3, issue status 1..6, priorities 1..5 (IssuePriority) and one
-- TimeEntryActivity, as in Redmine's default data.

set @role = 3;              -- the role given to the members (Developer in the default data)
set @activity = (select min(id) from enumerations where type = 'TimeEntryActivity');
set session cte_max_recursion_depth = 1000000;
set @base = timestamp('2026-01-01 00:00:00');
set @lft = (select coalesce(max(rgt), 0) from projects);

-- projects, modules, trackers, wikis, members
insert into projects (id, name, description, homepage, is_public, parent_id, created_on, updated_on, identifier, status, lft, rgt, inherit_members)
with recursive n(i) as (select 1 union all select i + 1 from n where i < 20)
select 1000000 + i, concat('Load ', lpad(i, 2, '0')), 'load test', '', 1, null, @base, @base, concat('load', lpad(i, 2, '0')), 1,
  @lft + 2 * i - 1, @lft + 2 * i, 0 from n;

insert into enabled_modules (project_id, name)
select p.id, m.name from projects p
join (select 'issue_tracking' name union all select 'time_tracking' union all select 'wiki') m
where p.id between 1000001 and 1000020;

insert into projects_trackers (project_id, tracker_id)
select p.id, t.id from projects p join trackers t on t.id in (1, 2, 3) where p.id between 1000001 and 1000020;

insert into wikis (project_id, start_page, status) select id, 'Wiki', 1 from projects where id between 1000001 and 1000020;

insert into members (user_id, project_id, created_on, mail_notification)
select u.id, p.id, @base, 0 from users u join projects p on p.id between 1000001 and 1000020
where u.type = 'User' and u.id between 2 and 99 and u.status = 1;

insert into member_roles (member_id, role_id)
select m.id, @role from members m where m.project_id between 1000001 and 1000020;

-- issues: 5,000 per project, created over a year, a third closed
insert into issues (id, tracker_id, project_id, subject, description, due_date, category_id, status_id, assigned_to_id, priority_id,
  fixed_version_id, author_id, lock_version, created_on, updated_on, start_date, done_ratio, estimated_hours, parent_id, root_id,
  lft, rgt, is_private, closed_on)
with recursive n(i) as (select 0 union all select i + 1 from n where i < 99999)
select 1000000 + i, 1 + i % 3, 1000001 + i % 20,
  concat('Load issue ', i, case i % 7 when 0 then ' database timeout' when 1 then ' login page' when 2 then ' export csv' else '' end),
  concat('Description of load issue ', i, '. Steps to reproduce: open the page, click the button, see the error.'),
  case when i % 4 = 0 then date(@base + interval (i % 400) day) end, null, 1 + i % 6,
  (select min(id) from users where type = 'User' and id between 2 and 99) + i % 3, 1 + i % 5, null, 1, 0,
  @base + interval (i * 5) minute, @base + interval (i * 5 + 600) minute, date(@base + interval (i % 365) day),
  (i % 11) * 10, null, null, 1000000 + i, 1, 2, 0,
  case when i % 6 >= 4 then @base + interval (i * 5 + 600) minute end
from n;

-- journals: 3 per issue, each with a status change
insert into journals (id, journalized_id, journalized_type, user_id, notes, created_on, private_notes, updated_on, updated_by_id)
with recursive n(i) as (select 0 union all select i + 1 from n where i < 299999)
select 1000000 + i, 1000000 + i div 3, 'Issue', 1, concat('Note ', i, ' on the issue: checked again, ', case i % 5 when 0 then 'still failing' else 'works for me' end),
  @base + interval ((i div 3) * 5 + (i % 3) * 120 + 10) minute, 0,
  @base + interval ((i div 3) * 5 + (i % 3) * 120 + 10) minute, null
from n;

insert into journal_details (journal_id, property, prop_key, old_value, value)
select id, 'attr', 'status_id', '1', '2' from journals where id >= 1000000;

-- time entries: 50,000
insert into time_entries (project_id, author_id, user_id, issue_id, hours, comments, activity_id, spent_on, tyear, tmonth, tweek, created_on, updated_on)
with recursive n(i) as (select 0 union all select i + 1 from n where i < 49999)
select 1000001 + (i * 2) % 20, 1, 1, 1000000 + i * 2, 0.5 + (i % 8) * 0.5, concat('work ', i), @activity,
  date(@base + interval (i % 365) day), year(@base + interval (i % 365) day), month(@base + interval (i % 365) day),
  weekofyear(@base + interval (i % 365) day), @base + interval i minute, @base + interval i minute
from n;

-- wiki pages: 2,000 in load01, a tree of 20 parents
insert into wiki_pages (id, wiki_id, title, created_on, protected, parent_id)
with recursive n(i) as (select 0 union all select i + 1 from n where i < 1999)
select 1000000 + i, (select id from wikis where project_id = 1000001), if(i = 0, 'Wiki', concat('Page_', i)), @base + interval i minute, 0,
  case when i = 0 then null when i <= 20 then 1000000 else 1000000 + 1 + i % 20 end
from n;

insert into wiki_contents (id, page_id, author_id, text, comments, updated_on, version)
select id, id, 1, concat('h1. ', title, '\n\nSee [[Wiki]] and #', id, '.\n\n* item one\n* item two\n\n{{child_pages}}'), '', created_on, 1
from wiki_pages where id >= 1000000;

insert into wiki_content_versions (wiki_content_id, page_id, author_id, data, compression, comments, updated_on, version)
select id, page_id, author_id, text, '', '', updated_on, 1 from wiki_contents where id >= 1000000;
