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
- **A collection comes in the child's default order** (by key) when none is asked for, as a query of a repository does.

## Consequences

- A purchase with more than 1000 items cannot be read together with its items in one request. They are read from the items' own repository, in pages, or as a slice of the collection.
- A consumer of the framework that read large collections whole, or with a `limit` above 1000, now gets a refusal (400 through REST).
- For a collection past the cap, the database still counts that parent's rows; they are not sent.
- The rows of one request are bounded level by level, not as a whole: a thousand rows at the top, each with a collection of up to a thousand, is the worst case of two levels.

## Alternatives considered

- **Refusing a collection asked again from inside one of its own elements** — reached through a 1:1 relation, a collection of an entity already on the path (an item's purchase with its items). It judges by the entity, not by the objects: the same entity may be reached again with other objects — an operator, and the operator who changed it, with the operators that one changed — and those requests would be refused. Even a rule on the inverse of the relation just crossed cannot tell them apart: an item's siblings and the operators changed by the same operator have the same shape. The volume it meant to stop is bounded by the cap on each collection.
