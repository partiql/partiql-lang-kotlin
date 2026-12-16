/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License").
 * You may not use this file except in compliance with the License.
 * A copy of the License is located at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * or in the "license" file accompanying this file. This file is distributed
 * on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 */

package org.partiql.plan;

import org.jetbrains.annotations.NotNull;
import org.partiql.plan.rel.*;
import org.partiql.plan.rel.RelAggregate.Measure;
import org.partiql.plan.rel.RelWith;
import org.partiql.plan.rex.*;
import org.partiql.plan.rex.RexCase.Branch;
import org.partiql.plan.rex.RexStruct.Field;
import org.partiql.spi.types.PTypeField;

import java.util.ArrayList;
import java.util.List;

import static org.partiql.plan.rex.RoutineRefAccessKt.attachRoutineRef;

/**
 * Operator rewriter is an abstract base visitor which recursively rewrites an operator tree.
 */
public abstract class OperatorRewriter<C> implements OperatorVisitor<Operator, C> {

    /**
     * Operator factory to use for rewrites.
     */
    private final Operators operators;

    /**
     * Base operator rewrites with standard operators factory.
     */
    public OperatorRewriter() {
        this.operators = Operators.STANDARD;
    }

    /**
     * Base operator rewrites with custom operators factory.
     */
    public OperatorRewriter(Operators operators) {
        this.operators = operators;
    }

    @NotNull
    @Override
    public Operator defaultReturn(@NotNull Operator operator, C ctx) {
        return operator;
    }

    @NotNull
    @Override
    public Operator defaultVisit(Operator operator, C ctx) {
        return operator;
    }

    @NotNull
    @Override
    public Operator visitAggregate(@NotNull RelAggregate rel, C ctx) {
        // rewrite input
        Rel input = rel.getInput();
        Rel input_new = visit(input, ctx, Rel.class);
        // rewrite measures
        List<Measure> measures = rel.getMeasures();
        List<Measure> measures_new = visitAll(measures, ctx, this::visitAggregateMeasure);
        // rewrite groups
        List<Rex> groups = rel.getGroups();
        List<Rex> groups_new = visitAll(groups, ctx, this::visitAggregateGroup);
        // rewrite aggregate
        if (input != input_new || measures != measures_new || groups != groups_new) {
            RelAggregate newOp = operators.aggregate(input_new, measures_new, groups_new);
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    @NotNull
    public Measure visitAggregateMeasure(@NotNull Measure measure, C ctx) {
        // rewrite args
        List<Rex> args = measure.getArgs();
        List<Rex> args_new = visitAll(args, ctx, this::visitAggregateGroup);
        // rewrite aggregate measure
        if (args != args_new) {
            return measure.copy(args_new);
        }
        return measure;
    }

    @NotNull
    public Rex visitAggregateGroup(@NotNull Rex rex, C ctx) {
        // rewrite aggregate group
        return visit(rex, ctx, Rex.class);
    }

    @Override
    public Operator visitCorrelate(@NotNull RelCorrelate rel, C ctx) {
        // rewrite left
        Rel left = rel.getLeft();
        Rel left_new = visit(left, ctx, Rel.class);
        // rewrite right
        Rel right = rel.getRight();
        Rel right_new = visit(right, ctx, Rel.class);
        // rewrite correlate
        if (left != left_new || right != right_new) {
            RelCorrelate newOp = operators.correlate(left_new, right_new, rel.getJoinType());
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    @NotNull
    @Override
    public Operator visitDistinct(@NotNull RelDistinct rel, C ctx) {
        // rewrite input
        Rel input = rel.getInput();
        Rel input_new = visit(input, ctx, Rel.class);
        // rewrite distinct
        if (input != input_new) {
            RelDistinct newOp = operators.distinct(input_new);
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    @NotNull
    @Override
    public Operator visitExcept(@NotNull RelExcept rel, C ctx) {
        // rewrite left
        Rel left = rel.getLeft();
        Rel left_new = visit(left, ctx, Rel.class);
        // rewrite right
        Rel right = rel.getRight();
        Rel right_new = visit(right, ctx, Rel.class);
        // rewrite except
        if (left != left_new || right != right_new) {
            RelExcept newOp = operators.except(left_new, right_new, rel.isAll());
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    @NotNull
    @Override
    public Operator visitExclude(@NotNull RelExclude rel, C ctx) {
        // rewrite input
        Rel input = rel.getInput();
        Rel input_new = visit(input, ctx, Rel.class);
        // rewrite exclusions
        List<Exclusion> exclusions = rel.getExclusions();
        List<Exclusion> exclusions_new = visitAll(exclusions, ctx, this::visitExclusions);
        // rewrite exclude
        if (input != input_new) {
            RelExclude newOp = operators.exclude(input_new, exclusions_new);
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    @NotNull
    public Exclusion visitExclusions(@NotNull Exclusion exclusion, C ctx) {
        // rewrite exclusion
        return exclusion;
    }

    @Override
    public Operator visitFilter(@NotNull RelFilter rel, C ctx) {
        // rewrite input
        Rel input = rel.getInput();
        Rel input_new = visit(input, ctx, Rel.class);
        // rewrite predicate
        Rex predicate = rel.getPredicate();
        Rex predicate_new = visit(predicate, ctx, Rex.class);
        // rewrite filter
        if (input != input_new || predicate != predicate_new) {
            RelFilter newOp = operators.filter(input_new, predicate_new);
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    @Override
    public Operator visitIntersect(@NotNull RelIntersect rel, C ctx) {
        // rewrite left
        Rel left = rel.getLeft();
        Rel left_new = visit(left, ctx, Rel.class);
        // rewrite right
        Rel right = rel.getRight();
        Rel right_new = visit(right, ctx, Rel.class);
        // rewrite intersect
        if (left != left_new || right != right_new) {
            RelIntersect newOp = operators.intersect(left_new, right_new, rel.isAll());
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    @Override
    public Operator visitIterate(@NotNull RelIterate rel, C ctx) {
        // rewrite rex
        Rex rex = rel.getRex();
        Rex rex_new = visit(rex, ctx, Rex.class);
        // rewrite iterate
        if (rex != rex_new) {
            RelIterate newOp = operators.iterate(rex_new);
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    @Override
    public Operator visitJoin(@NotNull RelJoin rel, C ctx) {
        // rewrite left
        Rel left = rel.getLeft();
        Rel left_new = visit(left, ctx, Rel.class);
        // rewrite right
        Rel right = rel.getRight();
        Rel right_new = visit(right, ctx, Rel.class);
        // rewrite condition
        Rex condition = rel.getCondition();
        Rex condition_new = visit(condition, ctx, Rex.class);
        // rewrite join
        if (left != left_new || right != right_new || condition != condition_new) {
            RelJoin newOp = operators.join(left_new, right_new, condition_new, rel.getJoinType());
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    @Override
    public Operator visitLimit(@NotNull RelLimit rel, C ctx) {
        // rewrite input
        Rel input = rel.getInput();
        Rel input_new = visit(input, ctx, Rel.class);
        // rewrite limit
        Rex limit = rel.getLimit();
        Rex limit_new = visit(limit, ctx, Rex.class);
        // rewrite limit
        if (input != input_new || limit != limit_new) {
            RelLimit newOp = operators.limit(input_new, limit_new);
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    @Override
    public Operator visitOffset(@NotNull RelOffset rel, C ctx) {
        // rewrite input
        Rel input = rel.getInput();
        Rel input_new = visit(input, ctx, Rel.class);
        // rewrite offset
        Rex offset = rel.getOffset();
        Rex offset_new = visit(offset, ctx, Rex.class);
        // rewrite offset
        if (input != input_new || offset != offset_new) {
            RelOffset newOp = operators.offset(input_new, offset_new);
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    @Override
    public Operator visitProject(@NotNull RelProject rel, C ctx) {
        // rewrite input
        Rel input = rel.getInput();
        Rel input_new = visit(input, ctx, Rel.class);
        // rewrite projections
        List<Rex> projections = rel.getProjections();
        List<Rex> projects_new = visitAll(projections, ctx, this::visitProjection);
        // rewrite projection
        if (input != input_new || projections != projects_new) {
            RelProject newOp = operators.project(input_new, projects_new);
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    @NotNull
    public Rex visitProjection(@NotNull Rex rex, C ctx) {
        // rewrite projection
        return visit(rex, ctx, Rex.class);
    }

    @Override
    public Operator visitScan(@NotNull RelScan rel, C ctx) {
        // rewrite rex
        Rex rex = rel.getRex();
        Rex rex_new = visit(rex, ctx, Rex.class);
        // rewrite scan
        if (rex != rex_new) {
            RelScan newOp = operators.scan(rex_new);
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    @Override
    public Operator visitSort(@NotNull RelSort rel, C ctx) {
        // rewrite input
        Rel input = rel.getInput();
        Rel input_new = visit(input, ctx, Rel.class);
        // rewrite collations
        List<Collation> collations = rel.getCollations();
        List<Collation> collations_new = visitAll(collations, ctx, this::visitCollation);
        // rewrite sort
        if (input != input_new || collations != collations_new) {
            RelSort newOp = operators.sort(input_new, collations_new);
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    @NotNull
    public Collation visitCollation(@NotNull Collation collation, C ctx) {
        // rewrite column
        Rex column = collation.getColumn();
        Rex column_new = visit(column, ctx, Rex.class);
        // rewrite collation
        if (column != column_new) {
            return new RewrittenCollation(column_new, collation.getOrder(), collation.getNulls());
        }
        return collation;
    }

    /**
     * A collation whose column was rewritten.
     */
    private static final class RewrittenCollation implements Collation {
        private final Rex column;
        private final Order order;
        private final Nulls nulls;

        private RewrittenCollation(Rex column, Order order, Nulls nulls) {
            this.column = column;
            this.order = order;
            this.nulls = nulls;
        }

        @Override
        public Rex getColumn() {
            return column;
        }

        @Override
        public Order getOrder() {
            return order;
        }

        @Override
        public Nulls getNulls() {
            return nulls;
        }
    }

    @Override
    public Operator visitUnion(@NotNull RelUnion rel, C ctx) {
        // rewrite left
        Rel left = rel.getLeft();
        Rel left_new = visit(left, ctx, Rel.class);
        // rewrite right
        Rel right = rel.getRight();
        Rel right_new = visit(right, ctx, Rel.class);
        // rewrite union
        if (left != left_new || right != right_new) {
            RelUnion newOp = operators.union(left_new, right_new, rel.isAll());
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    /**
     * Rewrites the seed and the recursive operand of {@code rel}, keeping its id, name, and set quantifier.
     *
     * @deprecated This feature is experimental and is subject to change.
     */
    @Deprecated
    @Override
    @SuppressWarnings("deprecation")
    public Operator visitRecursiveUnion(@NotNull RelRecursiveUnion rel, C ctx) {
        // rewrite seed
        Rel seed = rel.getSeed();
        Rel seed_new = visit(seed, ctx, Rel.class);
        // rewrite recursive
        Rel recursive = rel.getRecursive();
        Rel recursive_new = visit(recursive, ctx, Rel.class);
        // rewrite recursive union
        if (seed != seed_new || recursive != recursive_new) {
            RelRecursiveUnion newOp = operators.recursiveUnion(rel.getId(), rel.getName(), seed_new, recursive_new, rel.isAll());
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    @Override
    public Operator visitWith(@NotNull RelWith rel, C ctx) {
        // rewrite input
        Rel input = rel.getInput();
        Rel input_new = visit(input, ctx, Rel.class);
        // rewrite elements
        List<WithListElement> elements = rel.getElements();
        List<WithListElement> elements_new = visitAll(elements, ctx, this::visitWithListElement);
        // rewrite with
        if (input != input_new || elements != elements_new) {
            RelWith newOp = operators.with(input_new, elements_new);
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    public WithListElement visitWithListElement(@NotNull WithListElement element, C ctx) {
        Rex representation = element.getRepresentation();
        Rex representation_new = visit(representation, ctx, Rex.class);
        if (representation != representation_new) {
            return new WithListElement(element.getName(), representation_new, element.getColumns());
        }
        return element;
    }

    @Override
    public Operator visitUnpivot(@NotNull RelUnpivot rel, C ctx) {
        Rex rex = rel.getRex();
        Rex rex_new = visit(rex, ctx, Rex.class);
        if (rex != rex_new) {
            RelUnpivot newOp = operators.unpivot(rex_new);
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    /**
     * Rewrites the input, the window functions, the partitions, and the collations of {@code rel}.
     *
     * @deprecated This feature is experimental and is subject to change.
     */
    @Deprecated
    @Override
    @SuppressWarnings("deprecation")
    public Operator visitWindow(@NotNull RelWindow rel, C ctx) {
        // rewrite input
        Rel input = rel.getInput();
        Rel input_new = visit(input, ctx, Rel.class);
        // rewrite window functions
        List<WindowFunctionNode> functions = rel.getWindowFunctions();
        List<WindowFunctionNode> functions_new = visitAll(functions, ctx, this::visitWindowFunction);
        // rewrite partitions
        List<Rex> partitions = rel.getPartitions();
        List<Rex> partitions_new = visitAll(partitions, ctx, this::visitWindowPartition);
        // rewrite collations
        List<Collation> collations = rel.getCollations();
        List<Collation> collations_new = visitAll(collations, ctx, this::visitCollation);
        // rewrite window
        if (input != input_new || functions != functions_new || partitions != partitions_new || collations != collations_new) {
            // The window function bindings are the last fields of the window's type: its input fields, then one field
            // per window function.
            PTypeField[] fields = rel.getType().getFields();
            int start = fields.length - functions_new.size();
            if (start < 0) {
                throw new IllegalStateException(
                        "Cannot rewrite window: its type has " + fields.length + " fields, fewer than its "
                                + functions_new.size() + " window functions"
                );
            }
            List<String> bindings = new ArrayList<>(functions_new.size());
            for (int i = start; i < fields.length; i++) {
                bindings.add(fields[i].getName());
            }
            RelWindow newOp = operators.window(rel.getName(), input_new, bindings, functions_new, collations_new, partitions_new);
            newOp.setType(rel.getType());
            return newOp;
        }
        return rel;
    }

    /**
     * Rewrites the arguments of a window function; for an aggregate window function, these are the aggregate's
     * arguments.
     *
     * @deprecated This feature is experimental and is subject to change.
     */
    @Deprecated
    @NotNull
    @SuppressWarnings("deprecation")
    public WindowFunctionNode visitWindowFunction(@NotNull WindowFunctionNode function, C ctx) {
        List<Rex> arguments = function.getArguments();
        List<Rex> arguments_new = visitAll(arguments, ctx, this::visitRex);
        if (arguments != arguments_new) {
            return new WindowFunctionNode(
                    function.getSignature(),
                    arguments_new,
                    function.getAggregate(),
                    function.isDistinct(),
                    function.getRoutineRef()
            );
        }
        return function;
    }

    /**
     * @deprecated This feature is experimental and is subject to change.
     */
    @Deprecated
    @NotNull
    public Rex visitWindowPartition(@NotNull Rex rex, C ctx) {
        return visitRex(rex, ctx);
    }

    @Override
    public Operator visitArray(@NotNull RexArray rex, C ctx) {
        // rewrite values
        List<Rex> values = rex.getValues();
        List<Rex> values_new = visitAll(values, ctx, this::visitRex);
        // rewrite array
        if (values != values_new) {
            RexArray newOp = operators.array(values_new);
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @Override
    public Operator visitBag(@NotNull RexBag rex, C ctx) {
        // rewrite values (necessarily ascribes order)
        List<Rex> values = List.copyOf(rex.getValues());
        List<Rex> values_new = visitAll(values, ctx, this::visitRex);
        // rewrite bag
        if (values != values_new) {
            RexBag newOp = operators.bag(values_new);
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @Override
    public Operator visitCall(@NotNull RexCall rex, C ctx) {
        // rewrite args
        List<Rex> args = rex.getArgs();
        List<Rex> args_new = visitAll(args, ctx, this::visitRex);
        // rewrite call
        if (args != args_new) {
            RoutineRef routineRef = rex.getRoutineRef();
            RexCall newOp = operators.call(rex.getFunction(), args_new);
            if (routineRef != null) {
                attachRoutineRef(newOp, routineRef);
            }
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @Override
    public Operator visitCase(@NotNull RexCase rex, C ctx) {
        // rewrite match
        Rex match = rex.getMatch();
        Rex match_new = (match != null) ? visit(match, ctx, Rex.class) : null;
        // rewrite branches
        List<Branch> branches = rex.getBranches();
        List<Branch> branches_new = visitAll(branches, ctx, this::visitCaseBranch);
        // rewrite default
        Rex default_ = rex.getDefault();
        Rex default_new = (default_ != null) ? visit(default_, ctx, Rex.class) : null;
        // rewrite case
        if (match != match_new || branches != branches_new || default_ != default_new) {
            RexCase newOp = operators.caseWhen(match_new, branches_new, default_new);
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @NotNull
    public Branch visitCaseBranch(@NotNull Branch branch, C ctx) {
        // rewrite condition
        Rex condition = branch.getCondition();
        Rex condition_new = visit(condition, ctx, Rex.class);
        // rewrite result
        Rex result = branch.getResult();
        Rex result_new = visit(result, ctx, Rex.class);
        // rewrite branch
        if (condition != condition_new || result != result_new) {
            return RexCase.branch(condition_new, result_new);
        }
        return branch;
    }

    @Override
    public Operator visitCast(@NotNull RexCast rex, C ctx) {
        // rewrite operand
        Rex operand = rex.getOperand();
        Rex operand_new = visit(operand, ctx, Rex.class);
        // rewrite cast
        if (operand != operand_new) {
            RexCast newOp = operators.cast(operand_new, rex.getTarget());
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @Override
    public Operator visitCoalesce(@NotNull RexCoalesce rex, C ctx) {
        // rewrite args
        List<Rex> args = rex.getArgs();
        List<Rex> args_new = visitAll(args, ctx, this::visitRex);
        // rewrite coalesce
        if (args != args_new) {
            RexCoalesce newOp = operators.coalesce(args_new);
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @Override
    public Operator visitDispatch(@NotNull RexDispatch rex, C ctx) {
        // rewrite args
        List<Rex> args = rex.getArgs();
        List<Rex> args_new = visitAll(args, ctx, this::visitRex);
        // rewrite dispatch
        if (args != args_new) {
            RoutineRef routineRef = rex.getRoutineRef();
            RexDispatch newOp = operators.dispatch(rex.getName(), rex.getFunctions(), args_new);
            if (routineRef != null) {
                attachRoutineRef(newOp, routineRef);
            }
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @Override
    public Operator visitError(@NotNull RexError rex, C ctx) {
        return rex;
    }

    @Override
    public Operator visitLit(@NotNull RexLit rex, C ctx) {
        return rex;
    }

    /**
     * @deprecated This feature is experimental and is subject to change.
     */
    @Deprecated
    @Override
    @SuppressWarnings("deprecation")
    public Operator visitMap(@NotNull RexMap rex, C ctx) {
        // rewrite entries
        List<RexMap.Entry> entries = rex.getEntries();
        List<RexMap.Entry> entries_new = visitAll(entries, ctx, this::visitMapEntry);
        // rewrite map
        if (entries != entries_new) {
            RexMap newOp = operators.map(rex.getKeyType(), rex.getValueType(), entries_new);
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    /**
     * @deprecated This feature is experimental and is subject to change.
     */
    @Deprecated
    @Override
    @SuppressWarnings("deprecation")
    public Operator visitMapDynamic(@NotNull RexMapDynamic rex, C ctx) {
        // rewrite entries
        List<RexMap.Entry> entries = rex.getEntries();
        List<RexMap.Entry> entries_new = visitAll(entries, ctx, this::visitMapEntry);
        // rewrite map
        if (entries != entries_new) {
            RexMapDynamic newOp = operators.mapDynamic(entries_new);
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    /**
     * @deprecated This feature is experimental and is subject to change.
     */
    @Deprecated
    @NotNull
    @SuppressWarnings("deprecation")
    public RexMap.Entry visitMapEntry(@NotNull RexMap.Entry entry, C ctx) {
        // rewrite key
        Rex key = entry.getKey();
        Rex key_new = visitRex(key, ctx);
        // rewrite value
        Rex value = entry.getValue();
        Rex value_new = visitRex(value, ctx);
        // rewrite entry
        if (key != key_new || value != value_new) {
            return RexMap.entry(key_new, value_new);
        }
        return entry;
    }

    @Override
    public Operator visitNullIf(@NotNull RexNullIf rex, C ctx) {
        // rewrite v1
        Rex v1 = rex.getV1();
        Rex v1_new = visit(v1, ctx, Rex.class);
        // rewrite v2
        Rex v2 = rex.getV2();
        Rex v2_new = visit(v2, ctx, Rex.class);
        // rewrite nullif
        if (v1 != v1_new || v2 != v2_new) {
            RexNullIf newOp = operators.nullIf(v1_new, v2_new);
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @Override
    public Operator visitPathIndex(@NotNull RexPathIndex rex, C ctx) {
        // rewrite operand
        Rex operand = rex.getOperand();
        Rex operand_new = visit(operand, ctx, Rex.class);
        // rewrite index
        Rex index = rex.getIndex();
        Rex index_new = visit(index, ctx, Rex.class);
        // rewrite path index
        if (operand != operand_new || index != index_new) {
            RexPathIndex newOp = operators.pathIndex(operand_new, index_new);
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @Override
    public Operator visitPathKey(@NotNull RexPathKey rex, C ctx) {
        // rewrite operand
        Rex operand = rex.getOperand();
        Rex operand_new = visit(operand, ctx, Rex.class);
        // rewrite key
        Rex key = rex.getKey();
        Rex key_new = visit(key, ctx, Rex.class);
        // rewrite path key
        if (operand != operand_new || key != key_new) {
            RexPathKey newOp = operators.pathKey(operand_new, key_new);
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @Override
    public Operator visitPathSymbol(@NotNull RexPathSymbol rex, C ctx) {
        // rewrite operand
        Rex operand = rex.getOperand();
        Rex operand_new = visit(operand, ctx, Rex.class);
        // rewrite path symbol
        if (operand != operand_new) {
            RexPathSymbol newOp = operators.pathSymbol(operand_new, rex.getSymbol());
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @Override
    public Operator visitPivot(@NotNull RexPivot rex, C ctx) {
        // rewrite input
        Rel input = rex.getInput();
        Rel input_new = visit(input, ctx, Rel.class);
        // rewrite key
        Rex key = rex.getKey();
        Rex key_new = visit(key, ctx, Rex.class);
        // rewrite value
        Rex value = rex.getValue();
        Rex value_new = visit(value, ctx, Rex.class);
        // rewrite pivot
        if (input != input_new || key != key_new || value != value_new) {
            RexPivot newOp = operators.pivot(input_new, key_new, value_new);
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @Override
    public Operator visitSelect(@NotNull RexSelect rex, C ctx) {
        // rewrite input
        Rel input = rex.getInput();
        Rel input_new = visit(input, ctx, Rel.class);
        // rewrite constructor
        Rex constructor = rex.getConstructor();
        Rex constructor_new = visit(constructor, ctx, Rex.class);
        // rewrite select
        if (input != input_new || constructor != constructor_new) {
            RexSelect newOp = operators.select(input_new, constructor_new);
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @Override
    public Operator visitStruct(@NotNull RexStruct rex, C ctx) {
        // rewrite fields
        List<Field> fields = rex.getFields();
        List<Field> fields_new = visitAll(fields, ctx, this::visitStructField);
        // rewrite struct
        if (fields != fields_new) {
            RexStruct newOp = operators.struct(fields_new);
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @NotNull
    public Field visitStructField(@NotNull Field field, C ctx) {
        // rewrite key
        Rex key = field.getKey();
        Rex key_new = visit(key, ctx, Rex.class);
        // rewrite value
        Rex value = field.getValue();
        Rex value_new = visit(value, ctx, Rex.class);
        // rewrite field
        if (key != key_new || value != value_new) {
            return RexStruct.field(key_new, value_new);
        }
        return field;
    }

    @Override
    public Operator visitSubquery(@NotNull RexSubquery rex, C ctx) {
        // rewrite input
        Rel input = rex.getInput();
        Rel input_new = visit(input, ctx, Rel.class);
        // rewrite constructor
        Rex constructor = rex.getConstructor();
        Rex constructor_new = visit(constructor, ctx, Rex.class);
        // rewrite subquery
        if (input != input_new || constructor != constructor_new) {
            RexSubquery newOp = operators.subquery(input_new, constructor_new, rex.isScalar());
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @Override
    public Operator visitSubqueryComp(@NotNull RexSubqueryComp rex, C ctx) {
        // rewrite input
        Rel input = rex.getInput();
        Rel input_new = visit(input, ctx, Rel.class);
        // rewrite args
        List<Rex> args = rex.getArgs();
        List<Rex> args_new = visitAll(args, ctx, this::visitRex);
        // rewrite subquery comp
        if (input != input_new) {
            RexSubqueryComp newOp = operators.subqueryComp(input_new, args_new, rex.getComparison(), rex.getQuantifier());
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @Override
    public Operator visitSubqueryIn(@NotNull RexSubqueryIn rex, C ctx) {
        // rewrite input
        Rel input = rex.getInput();
        Rel input_new = visit(input, ctx, Rel.class);
        // rewrite args
        List<Rex> args = rex.getArgs();
        List<Rex> args_new = visitAll(args, ctx, this::visitRex);
        // rewrite subquery in
        if (input != input_new) {
            RexSubqueryIn newOp = operators.subqueryIn(input_new, args_new);
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @Override
    public Operator visitSubqueryTest(@NotNull RexSubqueryTest rex, C ctx) {
        // rewrite input
        Rel input = rex.getInput();
        Rel input_new = visit(input, ctx, Rel.class);
        // rewrite subquery test
        if (input != input_new) {
            RexSubqueryTest newOp = operators.subqueryTest(input_new, rex.getTest());
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @Override
    public Operator visitSpread(@NotNull RexSpread rex, C ctx) {
        // rewrite args
        List<Rex> args = rex.getArgs();
        List<Rex> args_new = visitAll(args, ctx, this::visitRex);
        // rewrite spread
        if (args != args_new) {
            RexSpread newOp = operators.spread(args_new);
            newOp.setType(rex.getType());
            return newOp;
        }
        return rex;
    }

    @Override
    public Operator visitTable(@NotNull RexTable rex, C ctx) {
        return rex;
    }

    @Override
    public Operator visitVar(@NotNull RexVar rex, C ctx) {
        return rex;
    }

    /**
     * A working table reference has no operands, so it is not rewritten.
     *
     * @deprecated This feature is experimental and is subject to change.
     */
    @Deprecated
    @Override
    @SuppressWarnings("deprecation")
    public Operator visitWorkingTable(@NotNull RexWorkingTable rex, C ctx) {
        return rex;
    }

    /**
     * Helper method to visit a rel and cast as rel.
     */
    @NotNull
    public final Rel visitRel(@NotNull Rel rel, C ctx) {
        return visit(rel, ctx, Rel.class);
    }

    /**
     * Helper method to visit a rex and cast as rex.
     */
    @NotNull
    public final Rex visitRex(@NotNull Rex rex, C ctx) {
        return visit(rex, ctx, Rex.class);
    }

    /**
     * Helper method to visit an operator and cast to the expected type.
     */
    @NotNull
    public final <T extends Operator> T visit(@NotNull Operator operator, C ctx, Class<T> clazz) {
        Operator o = visit(operator, ctx);
        if (clazz.isInstance(o)) {
            return clazz.cast(o);
        }
        return onError(o, clazz);
    }

    /**
     * Helper method to visit a list of operators and return a new list if any operator was rewritten.
     * Using this will drastically reduce rebuilds since a new list is created ONLY IF necessary.
     * Doing .stream().map().collect() will always create a new list, even if no operators were rewritten.
     */
    @NotNull
    public final <T> List<T> visitAll(@NotNull List<T> objects, C ctx, @NotNull Mapper<T, C> mapper) {
        if (objects.isEmpty()) {
            return objects;
        }
        boolean diff = false;
        List<T> mapped = new ArrayList<>(objects.size());
        for (T o : objects) {
            T t = mapper.apply(o, ctx);
            mapped.add(t);
            diff |= o != t;
        }
        return diff ? mapped : objects;
    }

    /**
     * Default error handling throws a ClassCastException.
     */
    @NotNull
    public <T extends Operator> T onError(@NotNull Operator o, @NotNull Class<T> clazz) {
        throw new ClassCastException("OperatorRewriter expected " + clazz.getName() + ", found: " + o.getClass().getName());
    }

    /**
     * Mapper interface for use with visitAll.
     * @param <T> type of operand
     * @param <C> type of context
     */
    public interface Mapper<T, C> {
        T apply(T op, C ctx);
    }
}
