alter table player add column last_bonus date;
alter table player alter column last_bonus set default current_date;
