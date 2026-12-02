# 0036. The row cap holds for the collections of a row

- **Date:** 2026-12-02
- **Status:** Accepted

## Context

`RowCap` bounds what a query returns: at most 1000 rows. A larger `limit` is refused, and a query without a limit that would bring more rows is refused, not cut short. It bounded the rows asked for, but not what came inside them:

- A row's collection (the items of a purchase) came whole, or with any `limit` the request named.
- A projection could ask, from each item, for its purchase with that purchase's items again. For a purchase of N items that is N × N rows, each with whatever was asked of it, a product's image for instance. One request by the least privileged role could make the database assemble an answer of any size.

## Decision

- **A collection follows the cap.**
  - A collection's `limit` above the cap is refused.
  - A collection without a limit that holds more rows than the cap is refused, not cut short.
  - The check costs no extra query: the aggregation is wrapped so that, past the cap, the database answers the count instead of the rows (`JsonQueryBuilder.capped`), and the reader of the collection refuses a count where the array would be.
- **The query builder judges no projection by the entities in it.** A projection may reach the same entity any number of times, through any relations: the same entity met again is not the same rows. An operator's record names the operator who last changed it, and "this operator, who changed it, and the records that one changed" is three different things.
- **The repository a query starts from checks the projection it is asked for** (`JsonQueryBuilder.setProjectionCheck`). Before such a query is built, the check receives the projection and refuses what the repository's model cannot deliver (400). It only refuses: it does not trim the projection and answer the rest.
  - Which relation is the way back of which is the repository's knowledge, not the library's.
  - In the Store, the repository of items refuses an item's purchase with its items, and the repository of purchases refuses the items of a purchase with their purchase's items again: each of N items would carry all N.
  - A query reached as a relation of another mapping follows the check of the mapping it started from.
- **A collection comes in the child's default order** (by key) when none is asked for, as a query of a repository does.

## Consequences

- A purchase with more than 1000 items cannot be read together with its items in one request. They are read from the items' own repository, in pages, or as a slice of the collection.
- A consumer of the framework that read large collections whole, or with a `limit` above 1000, now gets a refusal (400 through REST).
- For a collection past the cap, the database still counts that parent's rows; they are not sent.
- The protection is as good as the checks the repositories declare. A repetition that no repository refuses is answered, and the library does not bound how deep collections nest: a model with relations that go round is to be looked at when its mappings are written.

## Alternatives considered

- **Refusing a collection of an entity already on the path, reached through a 1:1 relation** (the first version of this decision): it takes an entity met again for the same rows. It would refuse an operator, the operator who changed it, and the records that one changed; a document, its reviewer, and the reviewer's documents.
- **Comparing the relation instead of the entity**, or letting a collection declare its way back: still wrong for an entity that refers to itself, whose same collection is reached twice for different rows; and it says only that one thing, where a check of the repository says whatever the repository knows of its data.
- **Bounding how deep collections nest:** it would refuse honest projections of other models while not stopping the N×N case, which is one collection deep.
- **Letting the repository rewrite the projection** (trim what makes no sense, answer the rest): the caller would get less than it asked for without being told. Refused, not cut, as with the row cap.
- **A budget of rows for the whole query:** a bound on volume that needs no knowledge of the model, but the database would have to count across the nesting. Left for if the checks prove not enough.
