# 0036. What a projection may ask is the repository's to say

- **Date:** 2026-12-02
- **Status:** Accepted

## Context

`RowCap` bounds what a query returns: at most 1000 rows. A larger `limit` is refused, and a query without a limit that would bring more rows is refused, not cut short. It bounded the rows asked for, but not what came inside them:

- A row's collection (the items of a purchase) came whole, or with any `limit` the request named.
- A projection could ask, from each item, for its purchase with that purchase's items again. For a purchase of N items that is N × N rows, each with whatever was asked of it, a product's image for instance. One request by the least privileged role could make the database assemble an answer of any size.

The library cannot tell which of these is a problem. Whether a collection may grow without bound, and which relation is the way back of which, is knowledge of the model.

## Decision

**The query builder judges no projection. The repository a query starts from checks the projection it is asked for.**

- **The check** (`JsonQueryBuilder.setProjectionCheck`). Before a query that starts from a mapping is built, the check receives the projection and refuses what the repository's model cannot deliver (400). It only refuses: it does not trim the projection and answer the rest. A query reached as a relation of another mapping follows the check of the mapping it started from.
- **A collection that may grow is asked with a limit.** The repository says which of its collections that is, and the most rows one projection may ask of it (`RowCap.requireLimit(collection, name, max)`): a projection that asks for the collection without a limit, or with one above the most, is refused. The caller pages it with the collection's offset. A collection the repository knows to be small needs no control, and its query pays for none.
- **A repetition is refused where the model knows it is one.** Which relation is the way back of which is the repository's knowledge.
- **The builder does not judge by the entities in a projection.** The same entity met again is not the same rows. An operator's record names the operator who last changed it, and "this operator, who changed it, and the records that one changed" is three different things.
- **A collection comes in the child's default order** (by key) when none is asked for, as a query of a repository does.

In the Store:

- The repository of purchases asks for a limit on a purchase's items, of at most `PurchaseRepository.MAX_ITEMS` (1000). A purchase of the Store has few items, so no limit is needed there; the rule is there as the reference's use of the mechanism.
- The repository of items refuses an item's purchase with its items, and the repository of purchases refuses the items of a purchase with their purchase's items again: each of N items would carry all N.

## Consequences

- The SQL of a collection carries no count and no cap: a query that needs no bound costs what it did.
- A collection asked with a limit is a slice: one that holds more rows comes cut at the limit, and the caller asks for the next slice. "Refused, not cut" holds for the rows of a query, not for the collections inside them.
- The protection is as good as the checks the repositories declare. A collection no repository bounds comes whole, and a repetition no repository refuses is answered: a model is to be looked at when its mappings are written.
- A consumer's request that names no limit on a collection its repository bounds gets a refusal (400 through REST).

## Alternatives considered

- **Capping every collection in the SQL** (the first version of this decision: past 1000 rows the aggregation answered the count instead of the rows, and the reader refused it): every collection asked without a limit paid for the count, and past the cap the database still assembled the rows before discarding them — for collections that, in most models, are small.
- **Refusing a collection of an entity already on the path, reached through a 1:1 relation:** it takes an entity met again for the same rows. It would refuse an operator, the operator who changed it, and the records that one changed; a document, its reviewer, and the reviewer's documents.
- **Comparing the relation instead of the entity**, or letting a collection declare its way back: still wrong for an entity that refers to itself, whose same collection is reached twice for different rows.
- **Bounding how deep collections nest:** it would refuse honest projections of other models while not stopping the N×N case, which is one collection deep.
- **Letting the repository rewrite the projection** (trim what makes no sense, answer the rest): the caller would get less than it asked for without being told.
- **A budget of rows for the whole query:** a bound on volume that needs no knowledge of the model, but the database would have to count across the nesting.
