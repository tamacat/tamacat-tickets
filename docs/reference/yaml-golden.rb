# Generates golden cases for RubyYaml (tamacat-tickets-core) with Psych, the YAML library Redmine uses.
#   GOLDEN_DB_USER=root GOLDEN_DB_PASSWORD=... bin/rails runner yaml-golden.rb > yaml-golden.txt
# Each line: <kind> TAB <canonical value> TAB <hex of the UTF-8 YAML text>
#   kind: db (a value stored by Redmine), case (hand-picked), random, dumponly (Psych does not load it back)
# Canonical value: n (nil) / t / f / i:<int> / s:<hex> / y:<hex> (symbol) / [a,b] / {k>v,k>v} / h<hex class>{...}
# Values that Psych cannot round-trip (dump(load(x)) != x) are reported on stderr and left out.

def hex(s) = s.dup.force_encoding('UTF-8').unpack1('H*')

def canon(v)
  case v
  when nil then 'n'
  when true then 't'
  when false then 'f'
  when Integer then "i:#{v}"
  when Symbol then "y:#{hex(v.to_s)}"
  when String then "s:#{hex(v)}"
  when Array then '[' + v.map { |x| canon(x) }.join(',') + ']'
  when Hash
    body = '{' + v.map { |k, x| "#{canon(k)}>#{canon(x)}" }.join(',') + '}'
    v.class == Hash ? body : "h#{hex(v.class.name)}#{body}"
  else raise "unsupported #{v.class}"
  end
end

def load(yaml) = Psych.unsafe_load(yaml)

$out = []
def emit(kind, value)
  yaml = Psych.dump(value)
  # dumponly: Psych does not load the value back (e.g. a nil key)
  kind = 'dumponly' unless (canon(load(yaml)) == canon(value) rescue false)
  $out << [kind, canon(value), hex(yaml)].join("\t")
rescue => e
  warn "skip #{kind}: #{e.message}"
end

# 1. values stored by Redmine (the verification databases)
columns = {
  'roles' => %w[permissions settings], 'queries' => %w[filters column_names sort_criteria options],
  'settings' => %w[value], 'custom_fields' => %w[possible_values format_store],
  'user_preferences' => %w[others], 'webhooks' => %w[events]
}
seen = {}
%w[redmine ref_en ref_ja ttkt_ja].each do |db|
  # GOLDEN_DB_USER / GOLDEN_DB_PASSWORD: a user that can read all four databases (root in the verification environment)
  config = ActiveRecord::Base.connection_db_config.configuration_hash.merge(database: db,
    username: ENV.fetch('GOLDEN_DB_USER', 'redmine'), password: ENV.fetch('GOLDEN_DB_PASSWORD', 'redminepw'))
  ActiveRecord::Base.establish_connection(config)
  conn = ActiveRecord::Base.connection
  columns.each do |table, cols|
    next unless conn.table_exists?(table)
    cols.each do |col|
      next unless conn.column_exists?(table, col)
      conn.select_values("select #{col} from #{table} where #{col} like '---%'").each do |text|
        next if seen[text]
        seen[text] = true
        value = load(text)
        if Psych.dump(value) == text
          $out << ['db', canon(value), hex(text)].join("\t")
        else
          warn "db value does not round-trip in Psych: #{text.inspect[0, 80]}"
        end
      end
    end
  end
end

# 2. hand-picked cases
strings = ['', ' ', 'a', 'abc', 'o', 'me', '=', '!', '*', '~', '-', '--', '---', '...', '- a', 'a - b', ':', ':a', 'a:', 'a: b',
  'a:b', '#', 'a #b', 'a#b', '?', '? a', '@a', '`a', '%a', '&a', '|', '>', "'", '"', "it's", 'say "hi"', '\\', 'a\\b',
  '1', '01', '089', '0x1F', '1_000', '1,000', '1.5', '.5', '1e3', '1.0e+3', '-1', '+1', '12:30', '1:20:30', '.inf', '-.inf', '.nan',
  'true', 'True', 'TRUE', 'false', 'yes', 'no', 'on', 'off', 'y', 'Y', 'n', 'N', 'null', 'Null', 'NULL', 'nil', 'yes!', 'onion',
  '2026-11-28', '2026-11-28 12:34:56', '2026-11-28T12:34:56Z', '2026-13-45', '2026-02-30',
  ' a', 'a ', "a\n", "a\nb", "a\n\nb", "\na", "a\n\n", "a\n b", " a\nb", "a\tb", "\t", "a\rb", "a\u0085b", "a b", "a b", "﻿a",
  "\u0000", "\u0007", "\e", 'テスト', 'A社', '日本語 テキスト', 'ä', '<<', '{a}', '[a]', 'a,b', 'a, b', '{', '}', '[', ']',
  'issue_created', 'issuesassignedtome', 'common_mark', 'aes-256-cbc', 'https://example.com/a?b=c#d', 'a b c', 'Line one. Line two.',
  'x' * 81, ('word ' * 30).strip, ('word ' * 30), ('long-' * 40), "#{'a' * 79} b", "#{'a' * 80} b c", ('日本語の長い文章です。' * 12),
  ('word ' * 20) + "\nnext line", "first\n" + ('word ' * 25), ':' + 'x' * 100, ('a ' * 70).strip]
strings.each { |s| emit('case', s); emit('case', [s]); emit('case', { 'k' => s }); emit('case', { s => 'v' }) if s.length <= 128 && !s.include?("\n") }
[nil, true, false, 0, 1, -42, 12345678901234, [], {}, [[]], [{}], { 'a' => [] }, { 'a' => {} }, { 'a' => nil }, [nil], [nil, 1],
  :sym, :"a b", :"", %i[view_issues add_issues], { a: 1 }, { 'status_id' => { operator: 'o', values: [''] } },
  [%w[id desc], %w[updated_on desc]], { 1 => 'a', 2 => 'b' }, { true => 1, nil => 2 }, [[1, [2, [3]]]],
  { 'a' => { 'b' => { 'c' => [1, { 'd' => 'e' }] } } }, [{ 'a' => 1, 'b' => [2, 3] }, { 'c' => {} }],
  ActiveSupport::HashWithIndifferentAccess.new('a' => 1, 'b' => ['x']), ActiveSupport::HashWithIndifferentAccess.new,
  { 'f' => ActiveSupport::HashWithIndifferentAccess.new('url_pattern' => '', 'edit_tag_style' => '') },
  [ActiveSupport::HashWithIndifferentAccess.new('x' => 'y')]].each { |v| emit('case', v) }

# 3. random strings and structures (fixed seed)
rnd = Random.new(Integer(ENV.fetch("GOLDEN_SEED", "20261128")))
alphabet = ('a'..'e').to_a + %w[A 0 1 9 _ - . : # ? ! & * % @ ` | > < ' " \\ , [ ] { } ~ = /] + [' ', ' ', ' ', "\n", "\t",
  'あ', '社', " ", "\u0085", " ", "﻿", "\u0001", "\u007f", "é", "\u{1F600}"]
words = %w[alpha beta gamma delta issue status 2026 x y yes no null true : - # ' "]
rand_str = lambda do
  case rnd.rand(10)
  when 0..6 then Array.new(rnd.rand(0..10)) { alphabet[rnd.rand(alphabet.size)] }.join
  when 7..8 then Array.new(rnd.rand(1..40)) { words[rnd.rand(words.size)] }.join(' ')
  else Array.new(rnd.rand(1..60)) { words[rnd.rand(words.size)] }.join([' ', ' ', "\n"][rnd.rand(3)])
  end
end
rand_value = lambda do |depth|
  r = rnd.rand(depth > 2 ? 6 : 9)
  case r
  when 0..3 then rand_str.call
  when 4 then [nil, true, false, rnd.rand(-1000..1000), :"#{%w[a b view_issues x_y][rnd.rand(4)]}"][rnd.rand(5)]
  when 5 then rand_str.call
  when 6 then Array.new(rnd.rand(0..3)) { rand_value.call(depth + 1) }
  else
    h = {}
    rnd.rand(0..3).times do
      k = rnd.rand(4).zero? ? :"k#{rnd.rand(9)}" : rand_str.call.tr("\n", ' ')[0, 40]
      h[k] = rand_value.call(depth + 1)
    end
    h
  end
end
Integer(ENV.fetch("GOLDEN_STRINGS", "2000")).times { s = rand_str.call; emit('random', [s]); emit('random', { 'k' => s }) }
Integer(ENV.fetch("GOLDEN_VALUES", "1000")).times { emit('random', rand_value.call(0)) }

puts $out
