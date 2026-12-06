create table depot (code varchar2(8), qty number);
create type crate_t as object (
  qty number,
  member procedure tag(p varchar2),
  member procedure num(p number),
  member procedure dated(p date),
  static procedure make(p number),
  member procedure rank_value(p number),
  member procedure rank_value(p pls_integer)
) not final;
/
create type box_t under crate_t (
  member procedure tag(p number),
  member procedure num(p pls_integer),
  member procedure run
);
/
create type box_list as table of box_t;
/
create type body box_t as
  member procedure tag(p number) is begin null; end;
  member procedure num(p pls_integer) is begin null; end;
  member procedure run is begin
    tag(1);
    self.tag('x');
  end;
end;
/
create procedure inspect_box(l_box box_t, l_list box_list, n number) is
  cursor named_items is select code from depot;
  l_row depot%rowtype;
begin
  for r in (select code, qty from depot) loop
    l_box.tag(r.code);
    l_box.tag(r.qty + 1);
    l_box.tag(r.code || 'x');
    l_box.tag(to_char(n));
  end loop;
  for r in named_items loop
    l_box.tag(r.code);
  end loop;
  l_box.tag(l_row.code);
  l_box.num(n);
  l_box.make(1);
  l_box.dated(1);
  l_box.rank_value(1);
  l_box.tag(null);
  l_list(1).tag('x');
  box_t.make(1);
  box_t.tag(1);
  l_box.tag();
  l_box.tag(p => 1, 2);
  box_t.tag(l_box, 1);
  box_t.tag(1, 2);
end;
/
