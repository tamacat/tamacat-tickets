admin = User.find(1)
User.current = admin
p = Project.create!(name: 'Demo', identifier: 'demo', enabled_module_names: Redmine::AccessControl.available_project_modules.map(&:to_s), tracker_ids: Tracker.pluck(:id))
u = User.new(firstname: '太郎', lastname: '山田', mail: 'taro@example.com'); u.login='taro'; u.password='Password123!'; u.save!
Member.create!(project: p, principal: u, role_ids: [Role.givable.first.id])
cf = IssueCustomField.create!(name: '顧客', field_format: 'list', possible_values: ['A社','B社'], is_for_all: true, tracker_ids: Tracker.pluck(:id))
i = Issue.create!(project: p, tracker: Tracker.first, subject: '最初のチケット', description: "**太字** テスト", author: admin, priority: IssuePriority.default || IssuePriority.first, custom_field_values: {cf.id => 'A社'})
c = Issue.create!(project: p, tracker: Tracker.first, subject: '子チケット', author: admin, priority: IssuePriority.first, parent_issue_id: i.id)
i.reload; i.init_journal(admin, "注記です"); i.status = IssueStatus.where(is_closed: false).second; i.custom_field_values = {cf.id => 'B社'}; i.save!
a = Attachment.create!(file: "hello world\n", filename: 'テスト.txt', author: admin, container: i, content_type: 'text/plain')
w = p.wiki; pg = WikiPage.new(wiki: w, title: 'Wiki'); pg.content = WikiContent.new(text: "h1. Wiki\n\n本文", author: admin); pg.save!
pg.content.text = "改訂"; pg.content.comments='v2'; pg.content.save!
q = IssueQuery.new(name: '自分の未完了', user: admin, project: p, visibility: 0); q.add_filter('status_id','o',['']); q.column_names=[:tracker,:status,:subject]; q.sort_criteria=[['id','desc']]; q.save!
TimeEntry.create!(project: p, issue: i, user: admin, author: admin, hours: 1.5, activity: TimeEntryActivity.first, spent_on: Date.today)
v = Version.create!(project: p, name: 'v1.0')
IssueRelation.create!(issue_from: i, issue_to: c, relation_type: 'relates') rescue nil
Watcher.create!(watchable: i, user: u)
Setting.rest_api_enabled = '1'
admin.api_key
puts "OK"
