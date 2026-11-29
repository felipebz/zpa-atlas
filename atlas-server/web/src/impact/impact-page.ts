// The impact had a page of its own: its addresses open the impact view of the entity's page, with the same options.
location.replace("entity.html" + (location.search ? location.search + "&" : "?") + "view=impact" + location.hash);
