create type body dock_t as
  member procedure dated(p date) is begin null; end;
  member procedure run is begin
    dated(1);
    self.dated(1);
    self.tag('x');
  end;
end;
/
